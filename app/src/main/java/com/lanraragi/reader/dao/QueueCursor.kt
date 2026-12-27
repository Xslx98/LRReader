package com.lanraragi.reader.dao

import android.os.Bundle
import java.util.UUID

/** Private to one explicit launch. Book uses the disjoint archive/TANK_ namespace. */
internal class QueueCursor(
    val profile: Long, val queue: String, val book: String, val replay: Boolean,
    val token: String = UUID.randomUUID().toString(),
) {
    fun bundle() = Bundle().apply {
        putLong("owner", profile)
        putString("queue", queue)
        putString("book", book)
        putBoolean("replay", replay)
        putString("token", token)
    }

    companion object {
        const val KEY = "shelf.cursor"
        const val OFFSET = "shelf.offset"
        fun read(data: Bundle?, key: Pair<Long, String>?): QueueCursor? {
            if (key == null || data == null || data.getLong("owner") != key.first) return null
            if (key.second != data.getString("book")) return null
            val queue = data.getString("queue") ?: return null
            val token = data.getString("token")?.takeIf { it.isNotBlank() } ?: return null
            return QueueCursor(key.first, queue, key.second, data.getBoolean("replay"), token)
        }
    }
}

internal class QueueStep(val name: String?, val index: Int, val size: Int, val next: ShelfBook?)

internal fun ShelfState.step(cursor: QueueCursor, skip: Set<String> = emptySet()): QueueStep? {
    if (!available(cursor.queue)) return null
    val ids = order(cursor.queue)
    val i = ids.indexOf(cursor.book)
    if (i < 0) return null
    val next = ids.asSequence().drop(i + 1).filterNot { it in skip }.mapNotNull { books[it] }
        .firstOrNull { cursor.replay || !it.finished }
    return QueueStep(queues[cursor.queue]?.name, i + 1, ids.size, next)
}
