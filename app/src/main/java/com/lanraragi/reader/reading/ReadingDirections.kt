package com.lanraragi.reader.reading

import android.os.SystemClock
import kotlinx.coroutines.sync.withLock
import android.content.Intent
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.settings.DirectionDefaults
import com.lanraragi.reader.dao.BookKey
import com.lanraragi.reader.client.api.LRRPageHeaderApi
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.settings.ReadingSettings
import com.lanraragi.reader.storage.StorageFile
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.distinctUntilChangedBy
import com.lanraragi.reader.util.suspendRunCatching

/** Owned by DataModule. The reader never waits for a network operation. */
class ReadingDirections internal constructor(
    private val db: AppDatabase,
    private val io: CoroutineScope,
    private val origin: (Long) -> String?,
    private val allowed: () -> Boolean,
    private val revision: (Long) -> Long = { 0 },
    cache: (Long) -> android.content.SharedPreferences? = { null },
) {
    internal val rules = DirectionRuleIndex(db, { id ->
        origin(id)?.takeIf(String::isNotEmpty)?.let { DirectionInputs.owner(it, revision(id)) }
    }, cache)

    internal fun categories(
        conn: com.lanraragi.reader.server.ServerConnection, source: String, items: List<com.lanraragi.reader.domain.Category>,
    ) {
        if (!mapping().needsEvidence) return
        io.launch {
            suspendRunCatching {
                rules.received(conn, source, items) {
                    policy != 2 && allowed() && !ForegroundReading.isActive &&
                        ProbeAccess.current(Settings.getContext(), true, downloadsActive()).permits(0)
                }
            }.onFailure { android.util.Log.w("Directions", "Category refresh failed") }
        }
    }

    /** A single optional local pass, never a shelf open or an online metadata fetch. */
    internal suspend fun queued(cursor: com.lanraragi.reader.dao.QueueCursor) {
        if (!allowed() || !mapping().needsEvidence) return
        db.invalidationTracker.createFlow("QUEUE_ITEM", "READING_QUEUE", "SHELF_BOOK").map {
            ServiceRegistry.dataModule.historyRepository.shelf.nextCandidate(cursor)
        }.distinctUntilChangedBy { it?.book }.collectLatest { row ->
            if (row == null) return@collectLatest
            val key = BookKey(cursor.profile, false, row.book)
            if (com.lanraragi.reader.client.api.isTankoubonId(row.book) || !automatic(key)) return@collectLatest
            val dir = DownloadDirResolver.localDownloadDir(Settings.getContext(), row.archive) ?: return@collectLatest
            if (allowed() && mapping().needsEvidence) evidence(request(key, row.archive, dir.absolutePath))
        }
    }

    internal suspend fun clear() {
        store.clear()
        launch.invalidate()
        for (profile in db.miscDao().getAllServerProfiles()) rules.forget(profile.id)
    }

    internal val store = DirectionStore(db)
    private val clock = SystemClock::elapsedRealtime
    internal val probes = DirectionProbe(io, clock)
    internal val launch = DirectionLaunch(io, clock, {
        if (valid(it)) store.trusted(it) else null
    }) { evidence(it) }

    internal enum class Lookup { SKIP, LAUNCH, RESTORE }

    internal suspend fun request(
        key: com.lanraragi.reader.dao.BookKey, archive: com.lanraragi.reader.domain.Archive?,
        directory: String?, tank: TankSessionSeed? = null, token: Long = System.nanoTime(),
        deadline: Long = SystemClock.elapsedRealtime() + 100,
        lookup: Lookup = Lookup.LAUNCH,
    ): DirectionRequest {
        val known = if (lookup != Lookup.SKIP) origin(key.profile) else null
        val remaining = if (lookup == Lookup.RESTORE) 8L else minOf(8, deadline - SystemClock.elapsedRealtime())
        val url = if (known != null || lookup == Lookup.SKIP) known else {
            kotlinx.coroutines.withTimeoutOrNull(remaining) { db.miscDao().findProfileById(key.profile)?.url }
        }
        return DirectionRequest(key, token, url.orEmpty(), archive, directory, tank, deadline, revision(key.profile))
    }

    internal fun mapping() = ReadingSettings.directionMapping()

    internal suspend fun redetect(request: DirectionRequest): DirectionEvidence = kotlinx.coroutines.withContext(
        io.coroutineContext.minusKey(kotlinx.coroutines.Job),
    ) {
        val refreshed = if (request.origin.isEmpty()) db.miscDao().findProfileById(request.key.profile)?.url else request.origin
        val fresh = request.copy(
            origin = refreshed.orEmpty(), deadline = SystemClock.elapsedRealtime() + 10000, revision = revision(request.key.profile),
        )
        evidence(fresh, true).withTags(fresh.tags())
    }

    internal suspend fun evidence(request: DirectionRequest, retry: Boolean = false): DirectionEvidence {
        if (!valid(request)) return DirectionEvidence()
        val result = if (request.key.tank) store.members(request, currentCoroutineContext())
        else if (request.directory != null) local(request, retry) else {
            val paths = request.paths()
            if (paths.isNullOrEmpty()) store.recent(request)?.result?.type
            else if (retry) remote(request, paths, 0L, true, emptySet())
            else {
                val source = DirectionInputs.remote(request.key, request.origin, request.revision, paths)
                store.read(source, paths)?.result?.type
            }
        }
        return if (valid(request)) rules.input(request.key, result) else DirectionEvidence()
    }

    private fun valid(request: DirectionRequest) =
        request.origin.isNotEmpty() && request.revision == revision(request.key.profile) &&
            (origin(request.key.profile) ?: request.origin) == request.origin

    private fun localInputs(request: DirectionRequest, context: kotlin.coroutines.CoroutineContext): DirectionInputs? {
        val files = DirImageFiles.listSorted(StorageFile(File(requireNotNull(request.directory))))
        if (files.isNullOrEmpty()) return null
        context.ensureActive()
        return DirectionInputs.local(request.key, request.origin, request.revision, files, request.archive?.pagecount ?: 0)
    }

    private suspend fun local(
        request: DirectionRequest, retry: Boolean, cached: DirectionSourceKey? = null,
    ): ComicType? {
        val input = if (cached == null) localInputs(request, currentCoroutineContext()) ?: return null else null
        currentCoroutineContext().ensureActive()
        val source = cached ?: requireNotNull(input).source
        // Cached remote pages are an explicit retry only. Inconclusive samples must fall through to HTTP.
        val known = if (cached == null) store.read(source) else null
        if ((!retry && known?.result?.type != null) || !allowed()) return known?.result?.type
        val lease = store.begin(source)
        val budget = if (cached != null) 500L else request.deadline - SystemClock.elapsedRealtime()
        val pages = probes.local(
            ProbeKey(source, null, lease.epoch), budget, known?.pages.orEmpty(), { valid(request) && allowed() }, retry,
        ) { index -> readHeader(input, source, index) }
        currentCoroutineContext().ensureActive()
        val fresh = if (retry) ComicGeometry.classify(source.total, pages).type else null
        if (cached != null && fresh == null) return null
        val published = pages.isNotEmpty() && valid(request) && store.publish(lease, pages, fresh != null)
        if (cached != null && !published) return null
        return fresh ?: ComicGeometry.update(source.total, known?.pages.orEmpty() + pages, known?.result).type
    }

    private fun readHeader(input: DirectionInputs?, source: DirectionSourceKey, index: Int): BodyPage? {
        val stream = if (input != null) input.file(index)?.openInputStream() else {
            val file = ReaderPageCache.getCacheFile(Settings.getContext(), source.cacheId(), index)
            if (LocalPage.probe(file)) file.inputStream() else null
        }
        return stream?.use { PageHeader.read(index, it) }
    }

    private val transport by lazy {
        LRRPageHeaderApi.Transport(ServiceRegistry.networkModule.pageStreamClient)
    }

    private val policy get() = DirectionDefaults(Settings.getPreferences()).policy

    // Probes run on IO. DownloadScheduler.isIdle belongs to the main thread.
    private fun downloadsActive() = ServiceRegistry.dataModule.downloadManager.progressTracker.progressFlow.value.isNotEmpty()

    private fun access(request: DirectionRequest, mode: Int, retry: Boolean): ProbeAccess {
        val active = allowed() && valid(request) && mapping().needsEvidence && mode == policy &&
            com.lanraragi.reader.server.ServerSession.getActiveProfileId() == request.key.profile
        return ProbeAccess.current(Settings.getContext(), active, downloadsActive() || (!retry && ForegroundReading.isActive))
    }

    private suspend fun automatic(key: BookKey): Boolean {
        val fields = ServiceRegistry.dataModule.bookPreferences?.read(key) ?: return false
        return ReadingSettings.KEY_READING_DIRECTION !in fields && BookChoice.from(fields) == BookChoice.AUTO
    }

    internal suspend fun detail(book: ReaderPageCache.WarmBook, paths: Array<String>, center: Int) {
        val archive = book.archive
        if (ForegroundReading.isActive || book.deadline != 0L || archive.serverProfileId <= 0) return
        if (!mapping().needsEvidence || !allowed()) return
        val key = BookKey(archive.serverProfileId, false, archive.arcid)
        if (!automatic(key)) return
        val open = request(key, archive, null)
        if (!valid(open) || open.paths() !== paths) return
        remote(open, paths, book.visibleSince, false, ReaderPageCache.detailPages(center, paths.size).toSet())
    }

    private suspend fun remote(
        open: DirectionRequest, paths: Array<String>, since: Long, retry: Boolean, pending: Set<Int>,
    ): ComicType? {
        val key = open.key
        val source = DirectionInputs.remote(key, open.origin, open.revision, paths)
        val known = store.read(source, paths)
        val mode = policy
        if (!retry && known?.result?.type != null) return known.result.type
        if (retry && allowed()) {
            val local = local(open, true, source)
            if (local != null) return local
        }
        if (!access(open, mode, retry).permits(mode)) return known?.result?.type
        val lease = store.begin(source)
        val server = ProbeServer(key.profile, open.revision)
        val pages = probes.detail(
            ProbeKey(source, server, lease.epoch).also { it.pending = pending }, since, mode, known?.pages.orEmpty(),
            { access(open, mode, retry) },
            retry,
        ) { index ->
            LRRPageHeaderApi.read(transport, open.origin, key.book, paths[index]) { PageHeader.read(index, it) }
        }
        currentCoroutineContext().ensureActive()
        if (pages.isNotEmpty() && valid(open) && open.paths() === paths) {
            val replace = retry && ComicGeometry.classify(paths.size, pages).type != null
            store.publish(lease, pages, replace)
        }
        return store.read(source, paths)?.result?.type
    }

    /** One short-lived collector per visible book. Only headers from files the reader already obtained. */
    internal inner class Natural(
        private val open: DirectionRequest,
        private val learned: (ComicType) -> Unit = {},
    ) {
        private val seen = BooleanArray(ComicSamples.LIMIT)
        private val samples = ArrayList<BodyPage>()
        private var saved: DirectionSnapshot? = null
        private var lease: DirectionLease? = null
        private var order: Array<String>? = null
        private val lock = kotlinx.coroutines.sync.Mutex()

        // A decisive sample can land between checkpoints, including votes from a previous session.
        private fun shouldSave(total: Int) = when (samples.size) {
            1, 2, 3, 5, 8, ComicSamples.LIMIT -> true
            else -> samples.size >= total - 2 || saved?.result?.type == null &&
                ComicGeometry.classify(total, saved?.pages.orEmpty() + samples).type != null
        }

        private fun resolved(url: String, epoch: Long): DirectionRequest? {
            if (epoch != open.revision || url != open.origin && open.origin.isNotEmpty()) return null
            return if (open.origin.isEmpty()) open.copy(origin = url) else open
        }

        suspend fun page(
            paths: Array<String>, index: Int, file: File, url: String = open.origin, epoch: Long = open.revision,
        ) = lock.withLock {
            val open = resolved(url, epoch) ?: return@withLock
            val key = open.key
            if (!valid(open)) return@withLock
            val region = ComicSamples.region(paths.size, index) ?: return@withLock
            if (order != null && order !== paths) return@withLock
            if (order == null) {
                order = paths
                lease = store.begin(DirectionInputs.remote(key, open.origin, open.revision, paths))
            }
            if (seen[region] || !file.isFile) return@withLock
            val page = file.inputStream().use { PageHeader.read(index, it) } ?: return@withLock
            seen[region] = true
            samples.add(page)
            val token = lease ?: return@withLock
            if (!shouldSave(paths.size)) return@withLock
            if (valid(open)) {
                store.publish(token, samples)
                saved = store.read(token.source, paths)
                saved?.result?.type?.let { learned(it) }
            }
        }
    }

    companion object {
        internal fun nearEnd(page: Int, count: Int) = page in 0 until count &&
            (count - page - 1 <= 5 || (page + 1L) * 5 >= count * 4L)

        internal const val AVAILABLE = true
        internal const val TOKEN = "direction_token"
        internal const val STATE = "direction_session"
        internal const val DEADLINE = "direction_deadline"

        internal fun restoreToken(intent: Intent, saved: android.os.Bundle?) {
            val token = saved?.getLong(TOKEN) ?: 0L
            if (token != 0L && intent.getLongExtra(TOKEN, 0L) == 0L) intent.putExtra(TOKEN, token)
        }

        internal fun transientState(intent: Intent, direction: Int): android.os.Bundle {
            ensureMarker(intent, SystemClock.elapsedRealtime())
            return android.os.Bundle().apply {
                putLong(TOKEN, intent.getLongExtra(TOKEN, 0))
                putInt("transient", direction)
            }
        }

        internal fun transientValue(intent: Intent, state: android.os.Bundle?): Int? {
            val token = intent.getLongExtra(TOKEN, 0)
            return state?.getInt("transient", -1)?.takeIf { it in 0..2 && token != 0L && token == state.getLong(TOKEN) }
        }

        internal fun mark(intent: Intent, started: Long = SystemClock.elapsedRealtime()) {
            if (AVAILABLE && ReadingSettings.autoDirection()) {
                ensureMarker(intent, started)
            }
        }

        internal fun ensureMarker(intent: Intent, started: Long) {
            if (intent.getLongExtra(TOKEN, 0) == 0L) intent.putExtra(TOKEN, System.nanoTime().let { if (it == 0L) 1L else it })
            if (!intent.hasExtra(DEADLINE)) intent.putExtra(DEADLINE, started + 100)
        }
    }
}
