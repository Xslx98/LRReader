package com.lanraragi.reader.tankoubon

import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRTankoubonApi
import com.lanraragi.reader.domain.Tankoubon
import com.lanraragi.reader.event.AppEventBus
import com.lanraragi.reader.event.TankMembershipChangedEvent
import com.lanraragi.reader.server.ServerConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Moves archives in and out of a server's tankoubons. [apply] is the detail
 * page's membership sheet (ONE archive, many tanks); the gallery list's
 * batch add (many archives, ONE tank) appends on its own and then runs the
 * same follow-ups: [seedTankCoverBestEffort], [placeBestEffort],
 * [syncAfterAddBestEffort] and [afterMembershipWritten]. The write is
 * multi-step (membership, then tag materialization and category promotion),
 * so [applyAsync] runs on [scope], a process scope (the IO scope when null):
 * cutting it off on a rotation or a closed sheet would leave the server
 * half-updated.
 *
 * @param afterAddSync tag materialization then static-category promotion
 *   after members joined a tank (spec 2026-09-22 §5.2 / §6); replaceable
 *   for tests, which keep their request counts about the membership writes
 */
class TankMembershipService(
    private val scope: CoroutineScope? = null,
    private val recentStore: TankRecentStore = TankRecentStore.default,
    private val placement: TankMemberPlacement = TankMemberPlacement(),
    private val afterAddSync: suspend (conn: ServerConnection, tankId: String, tankName: String, added: List<String>) -> Unit =
        { conn, tankId, tankName, added ->
            TankTagSyncer.afterAdd(conn.client, conn.baseUrl, tankId)
            TankCategorySyncer.afterAdd(conn.client, conn.baseUrl, tankId, tankName, added)
        },
) {

    /**
     * What [apply] did: the ids of every listed tank the archive is now in,
     * and whether a tank it joined was in title order and got it slotted in
     * (owner decision 2026-11-29: the feedback then says so).
     */
    data class Applied(val memberIds: List<String>, val sorted: Boolean)

    /**
     * Starts [apply] on the service's scope. [onResult] runs on that scope's
     * thread with the [Applied] outcome, or with the exception that stopped
     * the write (a locked tank surfaces as `LRRHttpException` 423).
     */
    @Suppress("LongParameterList")
    fun applyAsync(
        conn: ServerConnection,
        arcid: String,
        tanks: List<Tankoubon>,
        originalIds: Set<String>,
        checkedIds: Set<String>,
        onResult: (Result<Applied>) -> Unit,
    ): Job = (scope ?: ServiceRegistry.coroutineModule.ioScope).launch {
        val result = try {
            Result.success(apply(conn, arcid, tanks, originalIds, checkedIds))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
        onResult(result)
    }

    /**
     * Writes the diff between [originalIds] and [checkedIds] over [tanks]
     * (the tanks the sheet listed), then returns the ids of every listed
     * tank [arcid] is now in, in [tanks] order, and whether a joined tank
     * that was in title order got [arcid] slotted in ([TankMemberPlacement]).
     * Throws on the first failed membership call; the follow-ups after it
     * are best-effort.
     */
    suspend fun apply(
        conn: ServerConnection,
        arcid: String,
        tanks: List<Tankoubon>,
        originalIds: Set<String>,
        checkedIds: Set<String>,
    ): Applied {
        val client = conn.client
        val serverUrl = conn.baseUrl
        val joined = mutableListOf<TankMembershipChangedEvent.JoinedTank>()
        val left = mutableListOf<String>()
        var sorted = false
        // Rule 3 needs the tank's PRE-removal tags and member tags
        // (spec 2026-09-22 §5.2): snapshot every tank being left first.
        val beforeRemoval = tanks
            .filter { it.id in originalIds && it.id !in checkedIds }
            .mapNotNull { TankTagSyncer.snapshot(client, serverUrl, it.id) }
        // Sequential on purpose: the server appends members in call
        // order, and a locked tank should fail fast and visibly.
        for (tank in tanks) {
            val checked = tank.id in checkedIds
            if (checked == tank.id in originalIds) continue
            if (checked) {
                LRRTankoubonApi.addToTankoubon(client, serverUrl, tank.id, arcid)
                val wasEmpty = tank.archives.isEmpty()
                if (wasEmpty) {
                    seedTankCoverBestEffort(conn, tank.id)
                } else {
                    sorted = placeBestEffort(conn, tank.id, listOf(arcid)) || sorted
                }
                joined += TankMembershipChangedEvent.JoinedTank(tank.id, tank.name, wasEmpty)
            } else {
                LRRTankoubonApi.removeFromTankoubon(client, serverUrl, tank.id, arcid)
                left += tank.id
            }
        }
        // Materialize tank tags + promote static categories after the
        // membership writes (best-effort, spec 2026-09-22 §5 / §6).
        for (tank in joined) syncAfterAddBestEffort(conn, tank.id, tank.name, listOf(arcid))
        for (snap in beforeRemoval) {
            TankTagSyncer.afterRemove(client, serverUrl, snap, listOf(arcid))
            TankCategorySyncer.afterRemove(client, serverUrl, snap, listOf(arcid))
        }
        afterMembershipWritten(conn, joined.map { it.id })
        if (joined.isNotEmpty() || left.isNotEmpty()) {
            AppEventBus.postTankMembershipChangedEvent(TankMembershipChangedEvent(arcid, joined, left))
        }
        return Applied(tanks.filter { it.id in checkedIds }.map { it.id }, sorted)
    }

    /**
     * Best-effort cover seed for a tank that was EMPTY before the add:
     * the server's append endpoint never queues thumbnail generation (only
     * the whole-list JSON PUT does), so without this the tank would serve
     * the placeholder cover forever. Mirrors the web client's behavior of
     * ending up with the first member's cover. Failures are swallowed — the
     * membership write already succeeded and the cover is cosmetic.
     */
    suspend fun seedTankCoverBestEffort(conn: ServerConnection, tankId: String) {
        try {
            LRRTankoubonApi.updateTankThumbnail(conn.client, conn.baseUrl, tankId, globalPage1 = 1)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ignored: Exception) {
            // Cosmetic — see KDoc.
        }
    }

    /**
     * Best-effort [TankMemberPlacement.placeAdded]: a failure leaves [added]
     * where the appends put them, at the end, and reports no sort.
     */
    suspend fun placeBestEffort(conn: ServerConnection, tankId: String, added: Collection<String>): Boolean =
        try {
            placement.placeAdded(conn, tankId, added)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ignored: Exception) {
            false
        }

    /**
     * After [added] joined [tankId]: the tank's own tags become
     * `tank ∪ members` and it joins their static categories. Best-effort:
     * the syncers report their own failures (the shell's Snackbar), never
     * as a failed membership write.
     */
    suspend fun syncAfterAddBestEffort(conn: ServerConnection, tankId: String, tankName: String, added: List<String>) {
        try {
            afterAddSync(conn, tankId, tankName, added)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ignored: Exception) {
            // Best-effort — see KDoc.
        }
    }

    /**
     * After membership writes on [conn]'s server: drops its cached tank list
     * ([TankListCache], the detail row's names and member counts) and puts
     * [joinedIds] at the top of Recent, the first one on top.
     */
    fun afterMembershipWritten(conn: ServerConnection, joinedIds: List<String>) {
        TankListCache.invalidate(conn.baseUrl)
        for (id in joinedIds.asReversed()) recentStore.touch(conn.profileId, id)
    }

    companion object {
        /** The app's instance, on the process-wide IO scope. */
        val default: TankMembershipService by lazy { TankMembershipService() }
    }
}
