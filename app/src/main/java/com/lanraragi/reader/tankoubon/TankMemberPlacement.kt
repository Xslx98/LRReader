package com.lanraragi.reader.tankoubon

import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRTankoubonApi
import com.lanraragi.reader.cover.TankCoverCacheStamp
import com.lanraragi.reader.reading.TankPageMath
import com.lanraragi.reader.server.ServerConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Puts just-appended members where the tank's order says they belong
 * (owner decision 2026-11-29, [TankMemberOrderOps.placeAdded]): a tank that
 * was in title order is re-sorted with them in it, one whole-list PUT; a
 * hand-ordered tank keeps them after its order, where the append put them.
 *
 * The whole-list PUT makes upstream regenerate the cover from the first
 * member, so a remembered cover choice ([TankCoverChoiceStore]) is put back
 * now and once more after [reapplyDelayMs] on [scope] (default: the process
 * IO scope), because the regeneration job runs later.
 */
class TankMemberPlacement(
    private val choices: TankCoverChoiceStore = TankCoverChoiceStore.default,
    private val scope: CoroutineScope? = null,
    private val reapplyDelayMs: Long = TankCoverChoiceStore.REAPPLY_DELAY_MS,
) {

    /**
     * Places [added] (already appended) in [tankId]. Throws when the read or
     * the PUT fails; the cover re-apply is best-effort.
     * @return true when the tank is in title order afterwards, false when it
     *   keeps a hand-made order
     */
    suspend fun placeAdded(conn: ServerConnection, tankId: String, added: Collection<String>): Boolean {
        val full = LRRTankoubonApi.getTankoubonFull(conn.client, conn.baseUrl, tankId).result
        val byId = full.fullData.associateBy { it.arcid }
        val placed = TankMemberOrderOps.placeAdded(full.archives, added.toSet()) { byId[it]?.title.orEmpty() }
            ?: return false
        if (placed == full.archives) return true
        LRRTankoubonApi.updateTankoubon(conn.client, conn.baseUrl, tankId, archives = placed)
        TankListCache.invalidate(conn.baseUrl)
        val offsets = TankPageMath.pageOffsets(placed.map { byId[it]?.pagecount ?: 0 })
        val page1 = choices.coverPage1(tankId, placed, offsets) ?: return true
        putCoverQuietly(conn, tankId, page1)
        (scope ?: ServiceRegistry.coroutineModule.ioScope).launch {
            delay(reapplyDelayMs)
            putCoverQuietly(conn, tankId, page1)
        }
        return true
    }

    private suspend fun putCoverQuietly(conn: ServerConnection, tankId: String, page1: Int) {
        try {
            LRRTankoubonApi.updateTankThumbnail(conn.client, conn.baseUrl, tankId, page1)
            TankCoverCacheStamp.bump(tankId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ignored: Exception) {
            // Cosmetic: the order is written; the next reorder or set-cover retries.
        }
    }
}
