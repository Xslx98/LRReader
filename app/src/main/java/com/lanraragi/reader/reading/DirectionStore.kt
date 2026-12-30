package com.lanraragi.reader.reading

import androidx.room.withTransaction
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.BookKey
import com.lanraragi.reader.dao.DirectionCache
import java.nio.ByteBuffer
import kotlinx.coroutines.ensureActive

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

    // Callers already run on IO or Room's transaction thread. Avoid a second dispatcher queue on launch.
    private fun cached(key: BookKey) = dao.directionCache(key.profile, key.tank, key.book)

    // The file-list LRU owns immutable arrays. Never retain paths beyond their normal lifetime.
    private class Warm(paths: Array<String>, val stamp: String, val type: ComicType) {
        val pages = java.lang.ref.WeakReference(paths)
    }
    private val warm = android.util.LruCache<BookKey, Warm>(32)
    @Volatile private var generation = 0L

    @Synchronized fun invalidate(key: BookKey? = null) {
        generation++
        if (key == null) warm.evictAll() else warm.remove(key)
    }

    fun trusted(request: DirectionRequest): ComicType? {
        if (request.directory != null || request.key.tank) return null
        val paths = request.paths() ?: return null
        val hit = warm.get(request.key) ?: return null
        if (hit.pages.get() !== paths || !hit.stamp.startsWith(request.remotePrefix())) return null
        return hit.type
    }

    private fun DirectionRequest.remotePrefix() = DirectionInputs.owner(origin, revision) + "r"

    @androidx.annotation.WorkerThread
    fun read(source: DirectionSourceKey, paths: Array<String>? = null): DirectionSnapshot? {
        val before = generation
        val row = cached(source.key) ?: return null
        if (!row.matches(source)) return null
        val snapshot = row.snapshot()
        val type = snapshot?.result?.type
        if (paths != null && type != null) synchronized(this) {
            if (before == generation) warm.put(source.key, Warm(paths, source.stamp, type))
        }
        return snapshot
    }

    @androidx.annotation.WorkerThread
    fun recent(request: DirectionRequest): DirectionSnapshot? {
        val row = cached(request.key) ?: return null
        val count = request.archive?.pagecount ?: 0
        if (count > 0 && row.total != count || System.currentTimeMillis() - row.updated !in 0L..1800000L) return null
        if (!row.stamp.startsWith(request.remotePrefix())) return null
        return row.snapshot()
    }

    @androidx.annotation.WorkerThread
    fun members(request: DirectionRequest, context: kotlin.coroutines.CoroutineContext): ComicType? {
        val key = request.key
        val tank = request.tank ?: return null
        if (tank.profileId != key.profile || tank.tankId != key.book) return null
        val counts = tank.members.associate { it.arcid to it.pagecount }
        val owner = DirectionInputs.owner(request.origin, request.revision)
        var strips = 0
        var ordinary = 0
        for (ids in counts.keys.chunked(250)) {
            context.ensureActive()
            for (row in dao.memberGeometry(key.profile, ids)) {
                if (counts[row.book] != row.total || !row.stamp.startsWith(owner)) continue
                val type = row.snapshot()?.result?.type
                if (type == ComicType.STRIP) strips++ else if (type == ComicType.ORDINARY) ordinary++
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

    // Invalidate after commit so a reader of the old SQLite snapshot cannot refill the hot cache.
    private suspend fun mutate(key: BookKey?, block: suspend () -> Boolean): Boolean {
        var changed = true
        try {
            changed = db.withTransaction(block)
            return changed
        } finally {
            if (changed) invalidate(key)
        }
    }

    suspend fun publish(lease: DirectionLease, observations: List<BodyPage>, replace: Boolean = false) = mutate(lease.source.key) {
        val source = lease.source
        val key = source.key
        if (active[key] !== lease || dao.directionState().epoch != lease.epoch) return@mutate false
        if (dao.findProfileById(key.profile) == null) return@mutate false
        val row = cached(key)
        val prior = row?.takeIf { !replace && it.matches(source) }?.snapshot()
        val merged = ComicSamples.retain(source.total, prior?.pages.orEmpty() + observations)
        if (merged.isEmpty() || (merged == prior?.pages && row.version == ComicGeometry.VERSION)) return@mutate false
        if (row == null && dao.directionCount() >= 20_000) dao.trimDirectionCache()
        val decision = ComicGeometry.updateRetained(source.total, merged, prior?.result)
        dao.putDirectionCache(source.row(merged, decision))
        true
    }

    suspend fun remove(key: BookKey) = mutate(key) {
        active.remove(key)
        dao.removeDirectionCache(key.profile, key.tank, key.book)
        true
    }

    suspend fun clear() = mutate(null) {
        dao.fenceDirectionJobs()
        active.clear()
        dao.clearDirectionCache()
        true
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
