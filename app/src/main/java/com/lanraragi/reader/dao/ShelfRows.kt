package com.lanraragi.reader.dao

internal class ShelfRows(val books: List<ShelfBook>, val offline: Set<String>) {
    val done = books.count { it.finished }

    fun resume(replay: Boolean) = if (replay) books.firstOrNull()
        else books.filterNot { it.finished }.maxByOrNull { it.activity }

    fun filter(query: String, local: Boolean) = books.filter {
        (!local || it.book in offline) && it.archive.title.contains(query.trim(), ignoreCase = true)
    }
}

internal fun ShelfState.rows(queue: String?, local: Set<String>): ShelfRows {
    val list = if (queue == null) visible else order(queue).mapNotNull { books[it] }
    return ShelfRows(list, list.mapNotNullTo(hashSetOf()) { it.book.takeIf(local::contains) })
}

internal fun ShelfState.queueIds() = listOf(ShelfStore.LATER) +
    queues.values.filter { it.name != null && it.queueId != ShelfStore.LATER }.sortedBy { it.name }.map { it.queueId }
