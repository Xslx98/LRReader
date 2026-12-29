package com.lanraragi.reader.reading

import androidx.room.withTransaction
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.BookKey
import com.lanraragi.reader.dao.DirectionCache
import java.nio.ByteBuffer

/** Stamp covers normalized origin, account revision, content generation and ordered file identities. */
internal data class DirectionSourceKey(val key: BookKey, val stamp: String, val total: Int) {
    // Capture synchronously when the source is resolved, before scheduling any work.
    val captured = order.incrementAndGet()

    fun cacheId() = "${key.profile}-${stamp.takeLast(40)}"

    private companion object {
        val order = java.util.concurrent.atomic.AtomicLong()
    }

    init {
        require(key.profile > 0 && key.book.isNotBlank() && stamp.isNotBlank() && total > 0)
    }
}

internal class DirectionLease(val source: DirectionSourceKey, val epoch: Long) {
    var latest = source.captured
}
internal class DirectionSnapshot(val pages: List<BodyPage>, val result: GeometryResult)

/** Only original, display-oriented dimensions reach this boundary. Never persist label guesses here. */
internal class DirectionStore(private val db: AppDatabase) {
    private val dao = db.miscDao()
    // Access only inside Room's serialized write transactions. Expired leases fail closed.
    private val active = linkedMapOf<BookKey, DirectionLease>()

    private suspend fun cached(key: BookKey) = dao.directionCache(key.profile, key.tank, key.book)

    suspend fun read(source: DirectionSourceKey): DirectionSnapshot? =
        cached(source.key)?.takeIf { it.matches(source) }?.snapshot()

    suspend fun recent(request: DirectionRequest): ComicType? {
        val row = cached(request.key) ?: return null
        val count = request.archive?.pagecount ?: 0
        if (count > 0 && row.total != count || System.currentTimeMillis() - row.updated !in 0L..1800000L) return null
        if (!row.stamp.startsWith(DirectionInputs.owner(request.origin, request.revision) + "r")) return null
        return row.snapshot()?.result?.type
    }

    suspend fun members(request: DirectionRequest): ComicType? {
        val key = request.key
        val tank = request.tank ?: return null
        if (tank.profileId != key.profile || tank.tankId != key.book) return null
        val counts = tank.members.associate { it.arcid to it.pagecount }
        val owner = DirectionInputs.owner(request.origin, request.revision)
        var strips = 0
        var ordinary = 0
        for (ids in counts.keys.chunked(250)) {
            for (row in dao.memberGeometry(key.profile, ids)) {
                if (counts[row.book] != row.total || !row.stamp.startsWith(owner)) continue
                when (row.snapshot()?.result?.type) {
                    ComicType.STRIP -> strips++
                    ComicType.ORDINARY -> ordinary++
                    null -> Unit
                }
            }
        }
        if (strips + ordinary < minOf(2, counts.size)) return null
        return when {
            strips > 0 && strips >= ordinary * 3 -> ComicType.STRIP
            ordinary > 0 && ordinary >= strips * 3 -> ComicType.ORDINARY
            else -> null
        }
    }

    suspend fun begin(source: DirectionSourceKey): DirectionLease = db.withTransaction {
        val key = source.key
        val previous = active[key]
        val epoch = dao.directionState().epoch
        if (previous?.source == source && previous.epoch == epoch) {
            previous.latest = maxOf(previous.latest, source.captured)
            return@withTransaction previous
        }
        val lease = DirectionLease(source, epoch)
        if (previous == null || previous.epoch != epoch || source.captured > previous.latest) {
            active.remove(key)
            active[key] = lease
            if (active.size > 256) active.remove(active.keys.first())
        }
        lease
    }

    suspend fun publish(lease: DirectionLease, observations: List<BodyPage>, replace: Boolean = false): Boolean = db.withTransaction {
        val source = lease.source
        val key = source.key
        if (active[key] !== lease || dao.directionState().epoch != lease.epoch) return@withTransaction false
        if (dao.findProfileById(key.profile) == null) return@withTransaction false
        val row = cached(key)
        val prior = row?.takeIf { !replace && it.matches(source) }?.snapshot()
        val merged = ComicSamples.retain(source.total, prior?.pages.orEmpty() + observations)
        if (merged.isEmpty() || (merged == prior?.pages && row.version == ComicGeometry.VERSION)) return@withTransaction false
        if (row == null && dao.directionCount() >= 20_000) dao.trimDirectionCache()
        val decision = ComicGeometry.updateRetained(source.total, merged, prior?.result)
        dao.putDirectionCache(source.row(merged, decision))
        true
    }

    suspend fun remove(key: BookKey) = db.withTransaction {
        active.remove(key)
        dao.removeDirectionCache(key.profile, key.tank, key.book)
    }

    suspend fun clear() = db.withTransaction {
        dao.fenceDirectionJobs()
        active.clear()
        dao.clearDirectionCache()
    }

    private fun DirectionCache.matches(source: DirectionSourceKey) = stamp == source.stamp && total == source.total

    private fun DirectionCache.snapshot(): DirectionSnapshot? {
        if (samples.size !in RECORD..ComicSamples.LIMIT * RECORD || samples.size % RECORD != 0) return null
        val input = ByteBuffer.wrap(samples)
        val pages = List(samples.size / RECORD) { BodyPage(input.int, input.int, input.int) }
        if (ComicSamples.retain(total, pages) != pages) return null
        val previous = if (version == ComicGeometry.VERSION && trusted > 0) {
            GeometryResult(ComicType.entries.getOrNull(trusted - 1), pages.size)
        } else null
        return DirectionSnapshot(pages, ComicGeometry.updateRetained(total, pages, previous))
    }

    private fun DirectionSourceKey.row(pages: List<BodyPage>, result: GeometryResult): DirectionCache {
        val data = ByteBuffer.allocate(pages.size * RECORD)
        for (page in pages) data.putInt(page.index).putInt(page.width).putInt(page.height)
        return DirectionCache(
            key.profile, key.tank, key.book, stamp, ComicGeometry.VERSION, total,
            result.type?.let { it.ordinal + 1 } ?: 0, System.currentTimeMillis(), data.array(),
        )
    }

    private companion object {
        const val RECORD = 3 * Int.SIZE_BYTES
    }
}
