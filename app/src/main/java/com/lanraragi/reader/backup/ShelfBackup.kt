package com.lanraragi.reader.backup

import com.lanraragi.reader.client.api.archiveThumbnailUrl
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.client.api.requireValidCategoryMemberId
import com.lanraragi.reader.cover.TankCovers
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.QueueItem
import com.lanraragi.reader.dao.ReadingQueue
import com.lanraragi.reader.dao.ShelfBook
import com.lanraragi.reader.dao.ShelfHide
import com.lanraragi.reader.dao.ShelfState
import com.lanraragi.reader.dao.ShelfStore
import com.lanraragi.reader.dao.toArchiveJson
import com.lanraragi.reader.domain.Archive
import kotlinx.serialization.Serializable

@Serializable
class BackupShelf(
    val books: List<BackupShelfBook> = emptyList(),
    val hides: Map<String, Long> = emptyMap(),
    val queues: Map<String, BackupQueue> = emptyMap(),
)

@Serializable
class BackupShelfBook(val archive: Archive, val page: Int, val fraction: Float?, val activity: Long)

@Serializable
class BackupQueue(
    val name: String?, val edited: Long, val ordered: Long,
    val order: List<String>, val added: Map<String, Long>, val removed: Map<String, Long>,
)

internal fun exportShelf(db: AppDatabase, profile: Long): BackupShelf {
    val state = ShelfStore(db).snapshot(profile)
    val books = state.books.values.map {
        BackupShelfBook(it.archive.copy(thumbnailUrl = ""), it.page, it.fraction, it.activity)
    }
    val grouped = state.entries.groupBy { it.queueId }
    val queues = state.queues.mapValues { (id, queue) ->
        val (live, removed) = grouped[id].orEmpty().partition { it.position >= 0 }
        BackupQueue(
            queue.name, queue.edited, queue.ordered, live.map { it.book },
            live.associate { it.book to it.edited }, removed.associate { it.book to it.edited },
        )
    }
    return BackupShelf(books, state.hides, queues)
}

private fun stamp(value: Long): Long {
    require(value in 0 until Long.MAX_VALUE / 2)
    return value
}

/** Caller owns the restore transaction. Never trust a thumbnail URL supplied by a backup. */
internal suspend fun restoreShelf(db: AppDatabase, source: Long, profile: Long, incoming: BackupShelf) {
    val url = requireNotNull(db.miscDao().findProfileById(profile)).url
    val local = ShelfStore(db).snapshot(profile)
    val dao = db.shelfDao()
    val known = local.books.keys.toMutableSet()
    val books = incoming.books.mapNotNull { row ->
        val item = row.archive
        require(item.serverProfileId == source)
        val id = requireValidCategoryMemberId(item.arcid)
        require(row.page >= -1 && (row.page == -1 || row.page < item.pagecount))
        require(row.fraction == null || row.fraction in 0f..1f)
        known.add(id)
        if (stamp(row.activity) <= (local.books[id]?.activity ?: -1L)) return@mapNotNull null
        val thumb = if (isTankoubonId(id)) TankCovers.url(url, id) else archiveThumbnailUrl(url, id)
        val snapshot = item.copy(serverProfileId = profile, thumbnailUrl = thumb)
        ShelfBook(profile, id, snapshot.toArchiveJson(), row.page, row.fraction, row.activity)
    }
    require(incoming.books.distinctBy { it.archive.arcid }.size == incoming.books.size)
    dao.putBooks(books)
    dao.putHides(incoming.hides.mapNotNull { (id, time) ->
        if (id.isNotEmpty() && id != ShelfStore.SEEDED) requireValidCategoryMemberId(id)
        if (stamp(time) > (local.hides[id] ?: -1L)) ShelfHide(profile, id, time) else null
    })
    val names = retainedNames(local, incoming)
    for ((id, remote) in incoming.queues.toSortedMap()) {
        remote.validate(id)
        val old = local.queues[id]
        val name = mergedName(old, remote, names)
        val queue = ReadingQueue(
            profile, id, name, maxOf(old?.edited ?: 0, stamp(remote.edited)),
            maxOf(old?.ordered ?: 0, stamp(remote.ordered)),
        )
        dao.putQueues(listOf(queue))
        if (name == null) dao.dropItems(profile, id)
        else dao.putItems(mergeMembers(queue, local, remote, known))
    }
}

private fun BackupQueue.validate(id: String) {
    require(id == ShelfStore.LATER || java.util.UUID.fromString(id).toString() == id)
    require(if (id == ShelfStore.LATER) name == "" else name == null || name.isNotBlank())
    if (name == null) require(order.isEmpty() && added.isEmpty() && removed.isEmpty())
}

private fun retainedNames(local: ShelfState, incoming: BackupShelf) =
    local.queues.values.mapNotNull { old ->
        val remote = incoming.queues[old.queueId]
        if (remote != null && remote.wins(old)) null else old.name?.lowercase()
    }.toMutableSet()

private fun BackupQueue.wins(old: ReadingQueue) =
    edited > old.edited || (edited == old.edited && name == null)

private fun mergedName(old: ReadingQueue?, remote: BackupQueue, names: MutableSet<String>): String? {
    if (old != null && !remote.wins(old)) return old.name
    val base = remote.name?.trim() ?: return null
    var suffix = 2
    var name = base
    while (!names.add(name.lowercase())) name = "$base (${suffix++})"
    return name
}

private fun mergeMembers(queue: ReadingQueue, local: ShelfState, remote: BackupQueue, known: Set<String>): List<QueueItem> {
    require(remote.order.size == remote.added.size && remote.order.toSet() == remote.added.keys)
    require(remote.removed.keys.none { it in remote.added })
    val id = queue.queueId
    val existing = local.entries.filter { it.queueId == id }.associateBy { it.book }
    val localOrder = local.order(id)
    val ordered = if (remote.ordered > (local.queues[id]?.ordered ?: -1)) remote.order + localOrder else localOrder + remote.order
    val result = mutableListOf<QueueItem>()
    val removed = mutableListOf<QueueItem>()
    for (book in (ordered + existing.keys + remote.removed.keys).distinct()) {
        requireValidCategoryMemberId(book)
        val old = existing[book]
        val added = maxOf(old?.takeIf { it.position >= 0 }?.edited ?: -1, stamp(remote.added[book] ?: 0))
        val deleted = maxOf(old?.takeIf { it.position < 0 }?.edited ?: -1, remote.removed[book]?.let(::stamp) ?: -1)
        if (deleted >= added) {
            removed += QueueItem(queue.profile, id, book, -1, deleted)
        } else {
            require(book in known)
            result += QueueItem(queue.profile, id, book, result.size, added)
        }
    }
    return result + removed
}
