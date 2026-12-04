package com.lanraragi.reader.reading

import android.content.Context
import android.util.Log
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.client.api.LRRTankoubonApi
import com.lanraragi.reader.server.OrphanProfileException
import com.lanraragi.reader.server.ServerCapabilityCache
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.server.tracksProgress
import kotlinx.coroutines.CancellationException

/**
 * Pushes tank pages whose PUT failed (offline reading) once a server is
 * reachable again: at app start and on every return of connectivity. Before each push the server's current value is read
 * and [TankProgress.reconcile]d, so a page read here offline never
 * overwrites a position another device reached meanwhile.
 *
 * Each page goes to its tank's source profile, whatever profile is active.
 * The single-archive sibling is [ArchiveProgressOutbox]. All state lives in
 * [TankProgress]; this object holds none.
 */
object TankProgressOutbox {

    private const val TAG = "TankProgressOutbox"

    /**
     * Push the pending page of [tankId] on [profileId] if it still stands.
     * A network failure keeps it; a permanent HTTP 4xx (tank gone) or a
     * deleted profile drops it.
     *
     * @param fetch reads the tank's 1-indexed server progress (0: none, or a
     *   server that does not track progress)
     * @param put sends the 1-indexed page
     */
    @Suppress("LongParameterList")
    suspend fun flushOne(
        context: Context,
        profileId: Long,
        tankId: String,
        fetch: suspend (profileId: Long, tankId: String) -> Int,
        put: suspend (profileId: Long, tankId: String, page1: Int) -> Unit,
        clockMillis: () -> Long = System::currentTimeMillis,
    ) {
        if (TankProgress.pendingPage0(context, profileId, tankId) < 0) return
        try {
            val fetchedAt = clockMillis()
            TankProgress.reconcile(context, profileId, tankId, TankProgress.Server(fetch(profileId, tankId), fetchedAt))
            // Read after the fetch: a live session may have queued a newer page meanwhile.
            val page0 = TankProgress.pendingPage0(context, profileId, tankId)
            if (page0 < 0) return
            push(context, profileId, tankId, page0, put, clockMillis)
        } catch (e: CancellationException) {
            throw e
        } catch (e: LRRHttpException) {
            if (e.isPermanentClientError) {
                dropCurrent(context, profileId, tankId)
            } else {
                Log.e(TAG, "Tank progress push refused for now; kept for the next attempt", e)
            }
        } catch (e: OrphanProfileException) {
            Log.w(TAG, "Tank progress for a deleted profile dropped", e)
            dropCurrent(context, profileId, tankId)
        } catch (e: Exception) {
            Log.e(TAG, "Tank progress push failed; kept for the next attempt", e)
        }
    }

    /** [flushOne] for every pending page whose PUT failed or was orphaned ([TankProgress.outboxEntries]). */
    suspend fun flush(
        context: Context,
        fetch: suspend (profileId: Long, tankId: String) -> Int,
        put: suspend (profileId: Long, tankId: String, page1: Int) -> Unit,
    ) {
        for (entry in TankProgress.outboxEntries(context)) {
            flushOne(context, entry.profileId, entry.tankId, fetch, put)
        }
    }

    /** [flush] against the real servers. */
    suspend fun flushToServers(context: Context) {
        if (TankProgress.outboxEntries(context).isEmpty()) return
        flush(context, ::serverFetch, ::serverPut)
    }

    /** PUTs [page0]; a failure (cancellation included: it may not have landed) leaves it to the next flush. */
    @Suppress("LongParameterList")
    private suspend fun push(
        context: Context,
        profileId: Long,
        tankId: String,
        page0: Int,
        put: suspend (profileId: Long, tankId: String, page1: Int) -> Unit,
        clockMillis: () -> Long,
    ) {
        TankProgress.markSending(context, profileId, tankId, page0)
        try {
            put(profileId, tankId, page0 + 1)
        } catch (e: Exception) {
            TankProgress.markFailed(context, profileId, tankId)
            throw e
        }
        TankProgress.markSynced(context, profileId, tankId, page0, clockMillis())
    }

    private fun dropCurrent(context: Context, profileId: Long, tankId: String) =
        TankProgress.dropPending(context, profileId, tankId, TankProgress.pendingPage0(context, profileId, tankId))

    // Page 0 of the member list: the progress without every member's metadata.
    private suspend fun serverFetch(profileId: Long, tankId: String): Int {
        val conn = ServerConnections.forProfile(profileId)
        val progress = LRRTankoubonApi.getTankoubonFull(conn.client, conn.baseUrl, tankId, page = 0).result.progress
        return if (tracksProgress(conn)) progress else 0
    }

    private suspend fun serverPut(profileId: Long, tankId: String, page1: Int) {
        val conn = ServerConnections.forProfile(profileId)
        LRRTankoubonApi.updateTankProgress(
            conn.client, conn.baseUrl, tankId, page1, ServerCapabilityCache.tracksProgress(conn.baseUrl),
        )
    }
}
