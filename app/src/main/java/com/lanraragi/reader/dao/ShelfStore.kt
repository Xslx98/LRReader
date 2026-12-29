package com.lanraragi.reader.dao

import androidx.room.withTransaction
import com.lanraragi.reader.domain.Archive
import java.util.concurrent.atomic.AtomicLong

internal class ShelfState(
    val books: Map<String, ShelfBook>, val hides: Map<String, Long>,
    val queues: Map<String, ReadingQueue>, val entries: List<QueueItem>,
) {
    fun hiddenAt(id: String) = maxOf(hides[id] ?: 0, hides[""] ?: 0)
    val visible get() = books.values.filter { it.activity > hiddenAt(it.book) && !it.finished }

    fun order(id: String) = entries.filter { it.queueId == id && it.position >= 0 }.map { it.book }
    fun available(id: String) = id == ShelfStore.LATER || queues[id]?.name != null
}

internal class ShelfStore(private val db: AppDatabase) {
    private val dao = db.shelfDao()

    /** Capture at the event, before dispatch. Never restamp a deferred save. */
    fun tick(after: Long = 0L): Long = eventTime(after)

    companion object : androidx.room.RoomDatabase.Callback() {
        const val LATER = "later"
        const val SEEDED = "@seed"
        private val clock = AtomicLong()

        override fun onOpen(db: androidx.sqlite.db.SupportSQLiteDatabase) {
            db.query("SELECT MAX(IFNULL(MAX(activity),0), IFNULL((SELECT MAX(edited) FROM SHELF_HIDE),0)) FROM SHELF_BOOK")
                .use { if (it.moveToFirst()) eventTime(it.getLong(0)) }
        }

        fun eventTime(after: Long = 0L): Long {
            while (true) {
                val old = clock.get()
                val next = maxOf(System.currentTimeMillis(), old + 1, after + 1)
                if (clock.compareAndSet(old, next)) return next
            }
        }
    }

    @androidx.annotation.WorkerThread
    fun nextCandidate(cursor: QueueCursor): ShelfBook? {
        var offset = 0
        do {
            val rows = dao.following(cursor.profile, cursor.queue, cursor.book, offset)
            for (row in rows) if (cursor.replay || !row.finished) return row
            offset += rows.size
        } while (rows.size == 32)
        return null
    }

    suspend fun resolve(cursor: QueueCursor, skip: Set<String> = emptySet()) =
        db.withTransaction { snapshot(cursor.profile).step(cursor, skip) }

    suspend fun read(profile: Long) = db.withTransaction { snapshot(profile) }

    internal fun snapshot(profile: Long) =
        ShelfState(
            dao.books(profile).associateBy { it.book },
            dao.hides(profile).associate { it.book to it.edited },
            dao.queues(profile).associateBy { it.queueId },
            dao.items(profile),
        )

    suspend fun move(item: Archive, page: Int, at: Long, fraction: Float? = null) {
        val profile = item.serverProfileId
        if (profile <= 0 || page !in 0 until item.pagecount) return
        db.withTransaction {
            if (db.miscDao().findProfileById(profile) == null) return@withTransaction
            val current = dao.book(profile, item.arcid)
            if (current != null && current.activity >= at) return@withTransaction
            if ((dao.hidden(profile, item.arcid) ?: 0L) >= at) return@withTransaction
            dao.putBooks(listOf(ShelfBook(profile, item.arcid, item.toArchiveJson(), page, fraction, at)))
        }
    }

    suspend fun reset(profile: Long, id: String) {
        val at = tick()
        db.withTransaction {
            val old = dao.book(profile, id) ?: return@withTransaction
            if (old.activity >= at) return@withTransaction
            val item = old.archive.copy(progress = 0, lastreadtime = 0L)
            dao.putBooks(listOf(ShelfBook(profile, id, item.toArchiveJson(), -1, null, at)))
            if ((dao.hidden(profile, id) ?: 0) < at) dao.putHides(listOf(ShelfHide(profile, id, at)))
        }
    }

    suspend fun clear(profile: Long) = dismiss(profile, setOf(""))

    suspend fun dismiss(profile: Long, ids: Set<String>) {
        val at = tick()
        db.withTransaction {
            if (db.miscDao().findProfileById(profile) == null) return@withTransaction
            val prior = dao.hides(profile).associate { it.book to it.edited }
            dao.putHides(ids.filter { at > (prior[it] ?: 0) }.map { ShelfHide(profile, it, at) })
        }
    }

    suspend fun seed(profile: Long, pageFor: (String) -> Int?) {
        db.withTransaction {
            if (db.miscDao().findProfileById(profile) == null) return@withTransaction
            val hidden = dao.hides(profile).map { it.book }.toSet()
            if (SEEDED in hidden) return@withTransaction
            if ("" !in hidden) {
                val saved = dao.books(profile).filter { it.activity > 0 }.mapTo(hashSetOf()) { it.book }
                val items = db.archiveLocalStateDao().getHistoryByServer(profile).mapNotNull { row ->
                    val item = HistoryRepository.decodeOrNull(row.archiveJson) ?: return@mapNotNull null
                    if (item.serverProfileId != profile || item.arcid != row.arcid || item.title.isBlank()) return@mapNotNull null
                    if (item.arcid in saved || item.arcid in hidden) return@mapNotNull null
                    val page = pageFor(item.arcid) ?: return@mapNotNull null
                    if (page !in 1 until item.pagecount - 1) return@mapNotNull null
                    val scroll = row.historyScrollFraction.takeIf { row.historyScrollPage == page }
                    ShelfBook(profile, item.arcid, row.archiveJson, page, scroll, row.historyTime ?: 0)
                }
                dao.putBooks(items)
            }
            dao.putHides(listOf(ShelfHide(profile, SEEDED, 0)))
        }
    }

    suspend fun create(profile: Long, name: String): String {
        val id = java.util.UUID.randomUUID().toString()
        db.withTransaction {
            check(db.miscDao().findProfileById(profile) != null)
            val clean = name.trim()
            require(clean.isNotEmpty() && dao.queues(profile).none { it.name.equals(clean, true) })
            dao.putQueues(listOf(ReadingQueue(profile, id, clean, tick(), 0)))
        }
        return id
    }

    suspend fun rename(profile: Long, id: String, name: String) = db.withTransaction {
        val all = dao.queues(profile)
        val old = all.first { it.queueId == id && it.name != null }
        val clean = name.trim()
        require(id != LATER && clean.isNotEmpty() && all.none { it.queueId != id && it.name.equals(clean, true) })
        dao.putQueues(listOf(ReadingQueue(profile, id, clean, tick(old.edited), old.ordered)))
    }

    suspend fun removeQueue(profile: Long, id: String): Boolean = db.withTransaction {
        val queue = dao.queues(profile).find { it.queueId == id && it.name != null }
        if (id == LATER || queue == null) return@withTransaction false
        val at = tick(maxOf(queue.ordered, queue.edited))
        dao.dropItems(profile, id)
        dao.putQueues(listOf(ReadingQueue(profile, id, null, at, at)))
        true
    }

    private fun changeOrder(profile: Long, state: ShelfState, id: String, order: List<String>) {
        val queue = state.queues[id] ?: ReadingQueue(profile, LATER, "", 0, 0)
        val existing = state.entries.filter { it.queueId == id }.associateBy { it.book }
        val at = tick(maxOf(queue.ordered, existing.values.maxOfOrNull { it.edited } ?: 0))
        val live = order.toSet()
        check(live.size == order.size)
        val updates = mutableListOf<QueueItem>()
        order.forEachIndexed { i, book ->
            val old = existing[book]
            if (old?.position != i) {
                val edited = if (old == null || old.position < 0) at else old.edited
                updates += QueueItem(profile, id, book, i, edited)
            }
        }
        for (old in existing.values) {
            if (old.position >= 0 && old.book !in live) updates += QueueItem(profile, id, old.book, -1, at)
        }
        if (updates.isNotEmpty()) {
            dao.putQueues(listOf(ReadingQueue(profile, id, queue.name, queue.edited, at)))
            dao.putItems(updates)
        }
    }

    /** A new destination and its first members always commit together. */
    suspend fun into(
        profile: Long, target: String?, name: String?, from: String?, ids: Set<String>, move: Boolean, items: List<Archive>,
    ) = db.withTransaction {
        val to = target ?: create(profile, requireNotNull(name))
        if (from != null) transfer(profile, from, to, ids, move)
        else check(items.isNotEmpty() && add(profile, to, items))
    }

    suspend fun add(profile: Long, id: String, items: List<Archive>): Boolean = db.withTransaction {
        if (db.miscDao().findProfileById(profile) == null || items.any { it.serverProfileId != profile }) return@withTransaction false
        val state = snapshot(profile)
        if (!state.available(id)) return@withTransaction false
        val distinct = items.distinctBy { it.arcid }
        dao.putBooks(distinct.filterNot { it.arcid in state.books }.map { item ->
            val page = item.progress.coerceIn(0, item.pagecount.coerceAtLeast(0)) - 1
            ShelfBook(profile, item.arcid, item.toArchiveJson(), page, null, 0)
        })
        changeOrder(profile, state, id, (state.order(id) + distinct.map { it.arcid }).distinct())
        true
    }

    suspend fun reorder(profile: Long, id: String, order: List<String>) = db.withTransaction {
        val state = snapshot(profile)
        require(state.available(id) && order.toSet() == state.order(id).toSet())
        changeOrder(profile, state, id, order)
    }

    suspend fun clearQueue(profile: Long, id: String) = remove(profile, id, null)

    suspend fun remove(profile: Long, id: String, ids: Set<String>?) = db.withTransaction {
        val state = snapshot(profile)
        if (state.available(id)) changeOrder(profile, state, id, state.order(id).filter { ids != null && it !in ids })
    }

    suspend fun transfer(profile: Long, from: String, to: String, ids: Set<String>, move: Boolean) = db.withTransaction {
        val state = snapshot(profile)
        require(from != to && state.available(from) && state.available(to))
        val source = state.order(from)
        val ordered = (state.order(to) + source.filter { it in ids }).distinct()
        changeOrder(profile, state, to, ordered)
        if (move) changeOrder(profile, state, from, source.filterNot { it in ids })
    }
}
