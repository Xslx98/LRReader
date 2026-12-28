package com.lanraragi.reader.reading

import android.os.SystemClock
import android.content.Intent
import com.lanraragi.reader.Settings
import com.lanraragi.reader.client.api.LrrFileListCache
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.settings.ReadingSettings
import com.lanraragi.reader.storage.StorageFile
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Owned by DataModule. The reader never waits for a network operation. */
class ReadingDirections internal constructor(
    private val db: AppDatabase,
    private val io: CoroutineScope,
    private val origin: (Long) -> String?,
    private val allowed: () -> Boolean,
) {
    internal val store = DirectionStore(db)
    internal val probes = DirectionProbe(io, SystemClock::elapsedRealtime)
    internal val launch = DirectionLaunch(io, SystemClock::elapsedRealtime, ::evidence)

    internal suspend fun request(
        key: com.lanraragi.reader.dao.BookKey, archive: com.lanraragi.reader.domain.Archive?,
        directory: String?, tank: TankSessionSeed? = null, token: Long = System.nanoTime(),
        deadline: Long = SystemClock.elapsedRealtime() + 100,
        lookup: Boolean = true,
    ): DirectionRequest {
        val known = if (lookup) origin(key.profile) else null
        val remaining = minOf(8, deadline - SystemClock.elapsedRealtime())
        val url = if (known != null || !lookup) known else {
            kotlinx.coroutines.withTimeoutOrNull(remaining) { db.miscDao().findProfileById(key.profile)?.url }
        }
        return DirectionRequest(key, token, url.orEmpty(), archive, directory, tank, deadline)
    }

    internal fun mapping(): ComicDirection {
        val legacy = ReadingSettings.getReadingDirection()
        val prefs = Settings.getPreferences()
        return ComicDirection(
            prefs.getBoolean("direction_enabled", false), legacy,
            prefs.getInt("direction_ordinary", legacy), prefs.getInt("direction_strip", 2),
            prefs.getInt("direction_fallback", -1).takeIf { it in 0..2 },
        )
    }

    internal suspend fun evidence(request: DirectionRequest): DirectionEvidence {
        if (!valid(request) || request.key.tank) return DirectionEvidence()
        val result = if (request.directory != null) local(request) else {
            val paths = LrrFileListCache.get(request.origin, request.key.book)
            if (paths.isNullOrEmpty()) null else {
                val source = DirectionInputs.remote(request.key, request.origin, 0, paths)
                store.read(source)?.result?.type
            }
        }
        return if (valid(request)) DirectionEvidence(result) else DirectionEvidence()
    }

    private fun valid(request: DirectionRequest) =
        request.origin.isNotEmpty() && (origin(request.key.profile) ?: request.origin) == request.origin

    private suspend fun local(request: DirectionRequest): ComicType? {
        val dir = StorageFile(File(requireNotNull(request.directory)))
        val files = DirImageFiles.listSorted(dir)
        if (files.isNullOrEmpty()) return null
        currentCoroutineContext().ensureActive()
        val input = DirectionInputs.local(request.key, request.origin, 0, files, request.archive?.pagecount ?: 0)
        val known = store.read(input.source)
        if (known?.result?.type != null || !allowed()) return known?.result?.type
        val lease = store.begin(input.source)
        val pages = probes.local(
            ProbeKey(input.source, null, 0), request.deadline - SystemClock.elapsedRealtime(), known?.pages.orEmpty(),
            { valid(request) && allowed() },
        ) { index -> input.file(index)?.openInputStream()?.use { PageHeader.read(index, it) } }
        currentCoroutineContext().ensureActive()
        if (pages.isNotEmpty() && valid(request)) store.publish(lease, pages)
        return ComicGeometry.update(input.source.total, known?.pages.orEmpty() + pages, known?.result).type
    }

    companion object {
        // Dormant until the integrated acceptance round.
        internal const val AVAILABLE = false
        internal const val TOKEN = "direction_token"
        internal const val STATE = "direction_session"
        internal const val DEADLINE = "direction_deadline"

        internal fun mark(intent: Intent, started: Long = SystemClock.elapsedRealtime()) {
            if (AVAILABLE && Settings.getBoolean("direction_enabled", false)) {
                ensureMarker(intent, started)
            }
        }

        internal fun ensureMarker(intent: Intent, started: Long) {
            if (intent.getLongExtra(TOKEN, 0) == 0L) intent.putExtra(TOKEN, System.nanoTime().let { if (it == 0L) 1L else it })
            if (!intent.hasExtra(DEADLINE)) intent.putExtra(DEADLINE, started + 100)
        }
    }
}
