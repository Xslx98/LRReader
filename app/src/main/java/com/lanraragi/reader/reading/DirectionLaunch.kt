package com.lanraragi.reader.reading

import com.lanraragi.reader.dao.BookKey
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.settings.ReadingSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.launch

internal class DirectionRequest(
    val key: BookKey,
    val token: Long,
    val origin: String,
    val archive: Archive?,
    val directory: String?,
    val tank: TankSessionSeed? = null,
    val deadline: Long = Long.MAX_VALUE,
    val revision: Long = 0,
) {
    // A refreshed request may update metadata but cannot change the owning book.
    fun copy(
        origin: String = this.origin, token: Long = this.token, archive: Archive? = this.archive,
        directory: String? = this.directory, tank: TankSessionSeed? = this.tank,
        deadline: Long = this.deadline, revision: Long = this.revision,
    ) = DirectionRequest(key, token, origin, archive, directory, tank, deadline, revision)

    fun paths() = com.lanraragi.reader.client.api.LrrFileListCache.run {
        get(origin, scope(key.book, key.profile, revision))
    }

    /** Preserve namespace boundaries even for a hostile or malformed single value. */
    fun tags(): String = buildString {
        for ((ns, entries) in archive?.tags.orEmpty()) {
            if (',' in ns || ':' in ns) continue
            for (value in entries) {
                if (length + ns.length + value.length > 65534) return@buildString
                if (',' !in value) {
                    if (isNotEmpty()) append(',')
                    if (ns.isNotBlank()) append(ns).append(':')
                    append(value)
                }
            }
        }
    }
}

/** Share a launch between the click-triggered warmup and the activity. Detail predictions have separate tokens. */
internal class DirectionLaunch(
    private val io: CoroutineScope,
    private val clock: () -> Long,
    private val trusted: (DirectionRequest) -> ComicType? = { null },
    private val evidence: suspend (DirectionRequest) -> DirectionEvidence,
) {
    private class Entry(
        val key: BookKey, val origin: String, val revision: Long,
        val mapping: ComicDirection, val decision: CompletableDeferred<DirectionDecision>,
    )
    private val recent = linkedMapOf<Long, Entry>()

    suspend fun decide(request: DirectionRequest, mapping: ComicDirection, fields: Map<String, Int>): DirectionDecision {
        val pin = fields[ReadingSettings.KEY_READING_DIRECTION]
        val choice = BookChoice.from(fields)
        if (pin != null || !mapping.needsEvidence || choice != BookChoice.AUTO) {
            return mapping.resolve(pin, choice) { DirectionEvidence() }
        }
        val result = synchronized(recent) {
            val old = recent[request.token]?.takeIf {
                it.key == request.key && it.origin == request.origin && it.revision == request.revision
            }
            if (old != null && old.mapping == mapping) {
                old.decision
            } else {
                val next = CompletableDeferred<DirectionDecision>()
                val type = trusted(request)
                if (type != null) {
                    next.complete(mapping.resolve { DirectionEvidence(type) })
                } else {
                    val task = io.launch {
                        if (!next.isActive || request.deadline <= clock()) return@launch
                        val input = com.lanraragi.reader.util.suspendRunCatching { evidence(request) }.getOrNull()
                        next.complete(resolve(request, mapping, input))
                    }
                    next.invokeOnCompletion { task.cancel() }
                }
                recent[request.token] = Entry(request.key, request.origin, request.revision, mapping, next)
                if (recent.size > 6) recent.remove(recent.keys.first())
                next
            }
        }
        val budget = minOf(if (request.directory == null) 8L else 25L, request.deadline - clock())
        if (!result.isCompleted && withTimeoutOrNull(budget) { result.await() } == null) {
            result.complete(resolve(request, mapping, null))
        }
        return result.await()
    }

    private fun resolve(request: DirectionRequest, mapping: ComicDirection, input: DirectionEvidence?) =
        mapping.resolve { if (input?.geometry != null) input else (input ?: DirectionEvidence()).withTags(request.tags()) }

    fun invalidate() = synchronized(recent) { recent.clear() }
}
