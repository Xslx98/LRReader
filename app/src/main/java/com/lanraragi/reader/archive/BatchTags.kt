package com.lanraragi.reader.archive

import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.util.suspendRunCatching

/** Keep the wire spelling. In particular "misc:x" and "x" are different operands. */
class TagChange(val remove: String?, val add: String?) {
    init {
        require(remove != null || add != null)
        for (tag in listOfNotNull(remove, add)) {
            require(tag.isNotBlank() && tag == tag.trim() && ',' !in tag && tag.none { it.isISOControl() })
            require(tag.substringBefore(':') == tag.substringBefore(':').trimEnd())
            require(tag.substringAfter(':') == tag.substringAfter(':').trimStart())
            val namespace = tag.substringBefore(':').trim().lowercase()
            require(namespace.isNotBlank() && tag.substringAfter(':').isNotBlank())
            require(namespace !in setOf("rating", "source", "date_added", "timestamp"))
        }
    }

    fun apply(tags: List<String>): List<String> {
        if (remove == add || (remove != null && remove !in tags)) return tags
        val result = tags.filterTo(mutableListOf()) { it != remove }
        if (add != null && add !in result) result.add(add)
        return result
    }

    fun conflicts(old: List<String>, fresh: List<String>): Boolean =
        (remove != null && (remove in old) != (remove in fresh)) ||
            (add != null && (add in old) != (add in fresh))
}

enum class TagOutcome { CHANGED, UNCHANGED, CONFLICT, FAILED, UNSTARTED }

class TagSnapshot(val profile: Long, val rows: Map<String, List<String>?>) {
    val readable = rows.values.count { it != null }
    val counts = rows.values.filterNotNull().flatMap { it.distinct() }.groupingBy { it }.eachCount()
}

class BatchTags(
    private val writer: TagWriter,
    private val connect: suspend (Long) -> ServerConnection = { ServerConnections.forProfile(it) },
) {
    // One instance per dialog, including all retries. A profile can be edited in place.
    private var boundUrl: String? = null

    private suspend fun source(profile: Long): ServerConnection {
        val current = connect(profile)
        if (boundUrl == null) boundUrl = current.baseUrl
        check(current.profileId == profile && current.baseUrl == boundUrl)
        return current
    }

    suspend fun read(profile: Long, ids: List<String>): TagSnapshot {
        require(profile > 0)
        return TagSnapshot(profile, ids.distinct().associateWith { fetch(profile, it) })
    }

    private suspend fun fetch(profile: Long, id: String) = suspendRunCatching {
        val server = source(profile)
        writer.readStrict(server.client, server.baseUrl, id)?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }
    }.getOrNull()

    suspend fun preview(snapshot: TagSnapshot, change: TagChange): Map<String, TagOutcome> =
        snapshot.rows.mapValues { (id, old) ->
            val fresh = fetch(snapshot.profile, id)
            when {
                fresh == null || old == null -> TagOutcome.FAILED
                change.conflicts(old, fresh) -> TagOutcome.CONFLICT
                change.apply(fresh) == fresh -> TagOutcome.UNCHANGED
                else -> TagOutcome.CHANGED
            }
        }

    suspend fun apply(
        snapshot: TagSnapshot, change: TagChange, cancelled: () -> Boolean = { false },
        progress: (String, TagOutcome) -> Unit = { _, _ -> },
    ): Map<String, TagOutcome> = snapshot.rows.mapValues { (id, old) ->
        val result = when {
            cancelled() -> TagOutcome.UNSTARTED
            old == null -> TagOutcome.FAILED
            change.apply(old) == old -> TagOutcome.UNCHANGED
            else -> update(snapshot.profile, id, old, change, cancelled)
        }
        progress(id, result)
        result
    }

    private suspend fun update(
        profile: Long, id: String, old: List<String>, change: TagChange, cancelled: () -> Boolean,
    ): TagOutcome {
        val fresh = fetch(profile, id) ?: return TagOutcome.FAILED
        if (change.conflicts(old, fresh)) return TagOutcome.CONFLICT
        val next = change.apply(fresh)
        if (cancelled()) return TagOutcome.UNSTARTED
        val sent = suspendRunCatching {
            val server = source(profile)
            if (cancelled()) return TagOutcome.UNSTARTED
            val client = server.client.newBuilder().retryOnConnectionFailure(false).build()
            writer.write(client, server.baseUrl, id, next.joinToString(", "))
        }
        return if (sent.isSuccess || fetch(profile, id)?.toSet() == next.toSet()) TagOutcome.CHANGED else TagOutcome.FAILED
    }
}
