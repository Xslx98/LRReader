package com.lanraragi.reader.reading

import android.content.Context
import android.util.Log
import com.lanraragi.reader.BuildConfig
import com.lanraragi.reader.GetText
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRArchiveApi
import com.lanraragi.reader.client.api.data.LRRArchive
import com.lanraragi.reader.dao.SavedScroll
import com.lanraragi.reader.diagnostics.DiagLog
import com.lanraragi.reader.domain.ReaderChapterList
import com.lanraragi.reader.client.api.LrrFileListCache
import com.lanraragi.reader.client.api.resolvePageUrl
import com.lanraragi.reader.server.resolveSourceBaseUrl
import com.lanraragi.reader.download.DownloadPageRepair
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.reader.storage.StorageFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/**
 * GalleryProvider that fetches page images from a LANraragi server.
 *
 * Flow:
 * 1. start() -> calls LRRArchiveApi.extractArchive() on IO thread to get page paths
 * 2. onRequest(index) -> downloads the specific page image, decodes it, notifies UI
 * 3. Adjacent pages are preloaded (download only) for faster navigation
 *
 * **Hybrid mode** (non-null [downloadDir]): the archive has a partial local
 * download (in progress, paused or failed). Page files are then resolved,
 * created and adopted through a [HybridPageStore] over the download
 * directory instead of the reader cache — see that class for the on-disk
 * contract shared with the download worker.
 */
class LRRGalleryProvider(
    context: Context,
    private val arcId: String,
    private val serverProfileId: Long = 0L,
    private val downloadDir: File? = null,
) : GalleryProvider2() {

    private val context: Context = context.applicationContext

    /**
     * Profile the local page save is keyed by: the archive's source profile
     * (0 = legacy row -> active), as for the server URL below (audit
     * 2026-10-06b C37 / REL-04).
     */
    private val progressProfileId: Long = LocalReadingProgress.sourceProfile(serverProfileId)

    private val scrollFractions = ScrollFractionStore(diagName)

    /**
     * Source-profile base URL, resolved once at the top of [start] from
     * [serverProfileId] via [resolveSourceBaseUrl] so page downloads,
     * metadata and progress sync hit the server this archive belongs to —
     * not whatever profile is active (CLAUDE.md multi-profile rule). The
     * [serverUrlDeferred] is completed on the app IO scope (so a quick
     * stop() can't strand the progress syncer awaiting it); [serverUrl] is
     * the resolved value, set before the page-list fetch and therefore
     * before any onRequest page download can run.
     */
    @Volatile
    private var serverUrl: String = ""
    private val serverUrlDeferred = CompletableDeferred<String?>()

    // The archive's page paths, published before markReady (the page count lives in [lifecycle]).
    private val revision = com.lanraragi.reader.server.ServerSession.accountRevision(progressProfileId)
    private val scoped = LrrFileListCache.scope(arcId, progressProfileId, revision)

    internal var shouldObserve: () -> Boolean = { false }
    @Volatile internal var evidence: ReadingDirections.Natural? = null

    private fun observe(index: Int) {
        val collector = evidence ?: return
        if (!shouldObserve()) return
        val paths = pagePaths.get() ?: return
        providerScope?.launch {
            com.lanraragi.reader.util.suspendRunCatching {
                if (shouldObserve() && com.lanraragi.reader.settings.ReadingSettings.directionMapping().needsEvidence) {
                    collector.page(paths, index, getCacheFile(index), serverUrl, revision)
                }
            }.onFailure { Log.w(TAG, "Direction sample unavailable") }
        }
    }

    private val pagePaths = AtomicReference<Array<String>?>(null)

    internal override fun warmSource(page: Int) =
        pagePaths.get()?.let { WarmSource.remote(progressProfileId, serverUrl, it, revision) }

    // Provider-scoped so PRELOAD_PARALLELISM is a true global cap: several
    // pages bind near-simultaneously in scroll mode, and a per-invocation
    // semaphore would let each preloadPages batch independently admit
    // PRELOAD_PARALLELISM downloads (effective concurrency ≈ 2 × batches).
    private val preloadSemaphore = Semaphore(PRELOAD_PARALLELISM)

    // Header-only size reads of pages on disk, for two-page pairing.
    private val aspectProbe = PageAspectProbe(::hasPageAspect, ::recordPageBounds)
    private val openPageOnDisk: (Int) -> FileInputStream? = { index ->
        getCacheFile(index).takeIf(LocalPage::probe)?.let(::FileInputStream)
    }
    private val probeActive: () -> Boolean = { !isStopped }

    override val diagName: String get() = "lrr"

    override val progressTarget: ProgressTarget get() = ProgressTarget.Archive(arcId)

    override fun orientationHomeOf(index: Int): PageHome = PageHome(progressProfileId, arcId, index)

    override suspend fun progressServerUrl(): String? = serverUrlDeferred.await()

    // Cache directory for downloaded pages
    @Volatile private lateinit var cacheDir: File

    // Hybrid mode only: the download directory as the page store (null = plain streaming)
    private var store: HybridPageStore? = null

    // Shared OkHttpClient for page downloads (created once, reused)
    @Volatile
    private var pageClient: OkHttpClient? = null

    // Scope for all background work launched by this provider. Created in
    // start() and cancelled in stop() so that pending downloads, preloads,
    // and cache evictions don't outlive the gallery session.
    // SupervisorJob: one failing job doesn't cancel siblings.
    @Volatile
    private var providerScope: CoroutineScope? = null

    init {
        // The local save seeds the start page; the server's answer reconciles it in start().
        val saved = loadReadingProgress(this.context, arcId, progressProfileId)
        updateRestore { it.copy(startPage = saved) }
    }

    override fun start() {
        super.start()
        keepArchiveOrientations(context, progressProfileId, arcId)

        // Resolve the archive's source-profile base URL once, app-scoped so a
        // stop() that cancels providerScope can't strand the progress syncer
        // (which awaits this deferred). The page-list coroutine below awaits
        // the same deferred before fetching anything.
        launchSourceUrlResolve()

        // Initialize the provider's coroutine scope. Every background launch
        // in this class is scoped here and cancelled in stop(). Install the
        // app-wide [com.lanraragi.reader.module.CoroutineModule.exceptionHandler]
        // so any uncaught exception (e.g. an `async` child whose failure
        // races the outer `try { … pagesDeferred.await() … }` and reaches
        // the supervisor before await rethrows) is logged + reported to
        // Analytics instead of taking down the process via the default
        // thread UEH. Without this, a single LRRHttpException from the
        // file-list fetch crashed the gallery viewer when an archive's
        // local files were unreachable and the streaming fallback hit a
        // different server's 400.
        providerScope = CoroutineScope(
            SupervisorJob() +
                Dispatchers.IO +
                ServiceRegistry.coroutineModule.exceptionHandler
        )

        // Paths only here (start() runs on the main thread); the directories,
        // .nomedia markers and LRU access stamp are created first thing on
        // IO below, before any page can be requested.
        cacheDir = ReaderPageCache.getCacheDir(context, arcId)


        // Shared page-streaming client (no call cap, no HTTP cache) — see
        // INetworkModule.pageStreamClient for the rationale.
        pageClient = ServiceRegistry.networkModule.pageStreamClient

        // Load page list and metadata on background threads
        providerScope?.launch {
            try {
                // Wait for the source-profile URL before any fetch. Unlike
                // the Dir provider (whose file list is local and resolves in
                // parallel), this await is intrinsic: getFileList needs the
                // URL. A null resolution (a throw launchSourceUrlResolve swallowed) means
                // there is no server to stream from — surface an inline error
                // instead of an indefinite spinner.
                val resolvedUrl = serverUrlDeferred.await()
                if (resolvedUrl == null) {
                    markFailed(GetText.getString(R.string.lrr_error_load_pages_failed))
                    notifyDataChanged()
                    return@launch
                }
                serverUrl = resolvedUrl

                val client = ServiceRegistry.networkModule.longReadClient

                // Fire-and-forget: clear "new" flag (independent, no need to wait)
                launch { clearNewFlag(client) }

                // Parallel: fetch file list + server metadata + local fraction
                // The file list is the typical cold-open bottleneck on a
                // server with many files per archive. loadPageList returns
                // null instead of throwing: see there.
                val pagesDeferred = async { loadPageList(client) }
                val metadataDeferred = async { loadServerMetadata(client) }
                val fractionDeferred = async { loadScrollFraction() }

                // As soon as file list is ready, notify UI — page requests can start immediately
                val pages = publishPages(pagesDeferred.await()) ?: return@launch

                val finalPage = restoreProgress(pages, fractionDeferred, metadataDeferred)

                // Start preloading from resolved page
                observe(finalPage)
                preloadPages(finalPage)
            } catch (e: CancellationException) {
                // stop() mid-start: the reader is closing, nothing to report.
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to extract archive: ${e.message}", e)
                markFailed("Failed to load pages: ${e.message}")
                notifyDataChanged()
            }
        }
    }

    private fun launchSourceUrlResolve() {
        ServiceRegistry.coroutineModule.ioScope.launch {
            if (!serverUrlDeferred.isCompleted) {
                val url = try {
                    resolveSourceBaseUrl(
                        serverProfileId,
                        ServiceRegistry.dataModule.profileLookupCache,
                    )
                } catch (e: Exception) {
                    // resolveSourceBaseUrl never returns null — a deleted /
                    // orphaned source profile (or no active profile on the
                    // id==0 path) THROWS. Swallow to null here; the page-list
                    // coroutine turns that into an inline STATE_ERROR.
                    if (BuildConfig.DEBUG) {
                        Log.w(TAG, "Source profile resolve failed for arcid=$arcId: ${e.message}")
                    }
                    null
                }
                serverUrlDeferred.complete(url)
            }
        }
    }

    private suspend fun clearNewFlag(client: OkHttpClient) {
        try {
            LRRArchiveApi.clearNewFlag(client, serverUrl, arcId)
        } catch (e: Exception) {
            Log.w(TAG, "Clear new flag for archive $arcId", e)
        }
    }

    // Tries the in-memory cross-session cache first; on miss fetches and
    // stores. The fetch is wrapped in its own try/catch and returns null
    // on failure — without this, a transport-level error (e.g. HTTP 400
    // because the archive lives on a different profile than the active
    // one, or a network drop) would propagate out of the caller's `async`
    // to the parent Job and reach the supervisor unhandled, crashing the
    // process even though the `start` body has its own catch. Sentinel +
    // null check is the idiom that survives any exception-propagation-vs-
    // cancellation race here.
    private suspend fun loadPageList(client: OkHttpClient): Array<String>? =
        try {
            LrrFileListCache.get(serverUrl, scoped) ?: run {
                val fetched = LRRArchiveApi.getFileList(client, serverUrl, arcId)
                LrrFileListCache.put(serverUrl, scoped, fetched)
                fetched
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "[FETCH] file list failed for arcid=$arcId", e)
            null
        }

    private suspend fun loadServerMetadata(client: OkHttpClient): LRRArchive? {
        // Bounded: longReadClient has a 120s read timeout (sized for
        // archive extraction); a restore decision must not wait near
        // that long. withTimeoutOrNull is the coroutine backstop and
        // the callTimeout-bounded client aborts the in-flight HTTP
        // attempt near the same deadline.
        val metaClient = client.newBuilder()
            .callTimeout(METADATA_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .build()
        return withTimeoutOrNull(METADATA_TIMEOUT_MS) {
            try {
                LRRArchiveApi.getArchiveMetadata(metaClient, serverUrl, arcId)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "[PROGRESS] Failed to load server progress: ${e.message}")
                null
            }
        }
    }

    private suspend fun loadScrollFraction(): SavedScroll = scrollFractions.load(arcId, serverProfileId)

    /** Publishes the page list, or the error for a missing or empty one (then null). */
    private suspend fun publishPages(pages: Array<String>?): Array<String>? {
        if (pages == null) {
            // file-list fetch failed (loadPageList logged it); surface
            // a STATE_ERROR so GalleryActivity shows the inline error
            // view instead of an indefinite spinner.
            markFailed(GetText.getString(R.string.lrr_error_load_pages_failed))
            notifyDataChanged()
            return null
        }
        if (pages.isEmpty()) {
            // An archive with no pages: say so, instead of letting the
            // start-page clamp throw into the generic "failed" error.
            markFailed(GetText.getString(R.string.error_empty))
            notifyDataChanged()
            return null
        }
        check(revision == com.lanraragi.reader.server.ServerSession.accountRevision(progressProfileId))
        val cacheId = DirectionInputs.cacheId(progressProfileId, serverUrl, arcId, revision, pages)
        cacheDir = ReaderPageCache.ensureCacheDir(context, cacheId)
        store = downloadDir?.let {
            HybridPageStore(it, cacheDir, onRepairRequested = { DownloadPageRepair.requeueIfFinished(arcId) })
        }
        store?.ensureDir()
        pagePaths.set(pages)
        markReady(pages.size)
        Log.d(TAG, "Extracted ${pages.size} pages for $arcId")

        // Before notifyDataChanged(): see consumeWarmStartPage.
        consumeWarmStartPage(pages.size)

        notifyDataChanged()
        return pages
    }

    private suspend fun consumeWarmStartPage(pageCount: Int) {
        // Publish the warm decoded slot for the known local start page
        // BEFORE notifyDataChanged(), mirroring DirGalleryProvider:
        // notifyPageSucceed puts the image in the provider ImageCache so
        // the layout's first bind of the start page is a cache HIT and
        // never launches a redundant decode whose late delivery would
        // swap the texture and replay the 300ms fade-in (the open
        // flicker). The post-reconciliation consume in restoreProgress
        // still covers the case where server progress resolves to a
        // different page: consumeDecodedPage is index-matched and leaves
        // a non-matching slot intact, so at most one of the two consumes hits.
        consumeWarmSlot(arcId, restore.entryPage.coerceIn(0, pageCount - 1), " (pre-notify)", TAG)
    }

    /**
     * Stores and publishes the server's chapters, reconciles the start page with the
     * server's, consumes its warm slot, jumps there, and returns it.
     */
    private suspend fun restoreProgress(
        pages: Array<String>,
        fractionDeferred: Deferred<SavedScroll>,
        metadataDeferred: Deferred<LRRArchive?>,
    ): Int {
        // Resolve reading progress from server metadata (may already be available)
        val metadata = metadataDeferred.await()
        metadata?.let { restoreChapters(it, pages.size) }
        val localPage = restore.startPage
        var serverPage = localPage
        Log.i(TAG, "[PROGRESS] Local SP page=$localPage for arcid=$arcId")

        if (metadata != null) {
            Log.i(
                TAG,
                "[PROGRESS] Server metadata: progress=${metadata.progress}" +
                    " lastreadtime=${metadata.lastreadtime} arcid=${metadata.arcid}"
            )
            val localTs = loadReadingTimestamp(context, arcId, progressProfileId)
            val resolved = ReadingProgressReconciler.resolve(
                localPage, localTs, metadata.progress, metadata.lastreadtime
            )
            Log.i(
                TAG,
                "[PROGRESS] resolved page=$resolved (localPage0=$localPage/$localTs" +
                    " serverProgress1=${metadata.progress}/${metadata.lastreadtime})"
            )
            // Saved only when taken: once the user navigated, their page is the position.
            if (resolved != localPage && updateRestore { it.reconciled(resolved) }.startPage == resolved) {
                saveReadingProgress(context, arcId, resolved, progressProfileId)
            }
            serverPage = resolved
        }

        val finalPage = serverPage
        val saved = fractionDeferred.await()
        val finalFraction = saved.fractionOn(finalPage)
        Log.i(
            TAG,
            "[PROGRESS] Final resolved page=$finalPage fraction=$finalFraction saved=$saved"
        )
        DiagLog.i(
            DIAG_TAG,
            "lrr open ${arcId.take(8)} server=${metadata?.progress}@${metadata?.lastreadtime}" +
                " resolved=$finalPage fraction=$finalFraction savedPage=${saved.page} navigated=${restore.userNavigated}",
        )

        // Try the cross-session decoded slot (filled by the
        // detail-page warmup or the openHelper trigger). On a
        // hit we hand the Image straight to the GL pipeline.
        // awaitInflightWarmMs bridges the openHelper-trigger
        // race: when warm and provider start race in parallel,
        // a brief wait (here 300ms, ample for ~280ms LRR
        // decode) turns the otherwise-MISS into a HIT.
        consumeWarmSlot(arcId, finalPage, "", TAG)

        jumpToRestoredPage(pages.size, finalPage, finalFraction)
        return finalPage
    }

    private suspend fun restoreChapters(metadata: LRRArchive, pageCount: Int) {
        ChapterStore.of(context).update(progressProfileId, arcId, metadata.toc)
        publishChapters(ReaderChapterList(ChapterIndex.fromToc(metadata.toc, pageCount)))
    }

    private suspend fun jumpToRestoredPage(pageCount: Int, resolvedPage: Int, savedFraction: Float) {
        // Jump GalleryView to the resolved page (and apply the
        // intra-page fraction if any), strictly after the GL thread has
        // dispatched the onDataChanged publishPages enqueued: the jump
        // posts to the render-call queue, which a frame drains BEFORE the
        // idle queue that holds the notification, and onDataChanged ->
        // resetParameters() would then wipe the pending fraction (the
        // page opened at its top). Same barrier as DirGalleryProvider's.
        if (restore.resolve(resolvedPage, savedFraction) != null) {
            val gv = awaitGalleryView()
            Log.i(TAG, "[PROGRESS] GalleryView ref=${if (gv != null) "OK" else "NULL"}")
            if (gv == null) DiagLog.i(DIAG_TAG, "lrr jump dropped: no view")
            if (gv != null) {
                providerScope?.launch {
                    if (isStopped) return@launch
                    awaitGlIdleBarrier()
                    val gvRef = galleryView ?: return@launch
                    withContext(Dispatchers.Main) {
                        if (!isStopped && !restore.userNavigated) {
                            // Defensive: an empty page list would make
                            // coerceIn throw (max < min). Mirror
                            // DirGalleryProvider's guard.
                            val maxIndex = pageCount - 1
                            val target = if (maxIndex >= 0) {
                                resolvedPage.coerceIn(0, maxIndex)
                            } else {
                                resolvedPage
                            }
                            DiagLog.i(DIAG_TAG, "lrr jump page=$target fraction=$savedFraction")
                            if (savedFraction > 0f) {
                                gvRef.setCurrentPageScrollFraction(target, savedFraction)
                                Log.i(
                                    TAG,
                                    "[PROGRESS] setCurrentPageScrollFraction(" +
                                        "$target, $savedFraction) called"
                                )
                            } else {
                                gvRef.setCurrentPage(target)
                                Log.i(TAG, "[PROGRESS] setCurrentPage($target) called")
                            }
                        } else {
                            DiagLog.i(DIAG_TAG, "lrr jump dropped: navigated=${restore.userNavigated}")
                            Log.w(TAG, "[PROGRESS] skip jump (stopped or user navigated)")
                        }
                    }
                }
            }
        } else {
            val navigated = restore.userNavigated
            DiagLog.i(DIAG_TAG, "lrr no jump: navigated=$navigated")
            if (navigated) Log.i(TAG, "[PROGRESS] restore skipped: user navigated")
        }
    }

    override fun stop() {
        super.stop()
        pageClient = null

        // Evict old archive caches on the application-scoped IO scope so the
        // cleanup still runs after the provider's own scope is cancelled below.
        ServiceRegistry.coroutineModule.ioScope.launch {
            ReaderPageCache.cleanupOldCaches(context)
        }

        // Cancel all in-flight provider jobs (start extraction, onRequest
        // downloads, preloads, onPageRead progress sync).
        providerScope?.cancel()
        providerScope = null

        // Coroutine cancellation can't interrupt blocking execute()/body reads:
        // sever the sockets so in-flight page streams end now, and forget the
        // jobs (the stopped lifecycle keeps new requests out). A request that
        // slips past the stopped check before registration runs to completion
        // harmlessly (its failure path is silenced by the stopped flag).
        jobs.clear()
    }

    override fun writeLocalProgress(page: Int) {
        saveReadingProgress(context, arcId, page, progressProfileId)
    }

    override fun putScrollFraction(page: Int, fraction: Float) =
        scrollFractions.save(arcId, serverProfileId, page, fraction)

    override fun getImageFilename(index: Int): String {
        return String.format(
            Locale.US,
            "lrr-%s-%04d",
            arcId.substring(0, minOf(8, arcId.length)),
            index + 1
        )
    }

    override fun save(index: Int, file: StorageFile): Boolean {
        val cached = getCacheFile(index)
        if (!cached.exists()) return false
        return try {
            FileInputStream(cached).use { fis ->
                file.openOutputStream().use { os ->
                    val buffer = ByteArray(BUFFER_SIZE)
                    var read: Int
                    while (fis.read(buffer).also { read = it } != -1) {
                        os.write(buffer, 0, read)
                    }
                }
            }
            true
        } catch (e: IOException) {
            Log.e(TAG, "Failed to save page $index", e)
            false
        }
    }

    override fun save(index: Int, dir: StorageFile, filename: String): StorageFile? {
        val cached = getCacheFile(index)
        if (!cached.exists()) return null
        val dst = dir.createFile(filename) ?: return null
        return if (save(index, dst)) dst else null
    }

    override fun onRequest(index: Int) {
        val paths = pagePaths.get()
        if (paths == null || index < 0 || index >= paths.size) {
            notifyPageFailed(index, "Page not available")
            return
        }

        // Skip if this page is already being downloaded. The tracker remembers
        // the rebind: if the in-flight job turns out to be a CANCELLED one
        // (scroll-away then scroll-back races onCancelRequest against the
        // job's finally), its quiet PageCancelledException path would
        // otherwise leave this rebound page on an infinite spinner.
        val token = jobs.begin(index) ?: return

        notifyPageWait(index)

        // Download and decode on IO thread. Launch on the provider scope so
        // that stop() can cancel pending downloads.
        val scope = providerScope
        if (scope == null) {
            // stop() was called after onRequest arrived — skip silently
            jobs.abandon(index, token)
            return
        }
        scope.launch {
            var cancelled = false
            try {
                downloadAndDecodePage(index)

                // Preload adjacent pages after successful load
                preloadPages(index)
            } catch (ignored: PageCancelledException) {
                // stop()/onCancelRequest severed the call deliberately — not a
                // failure. Stay quiet so a recycled tile doesn't show an error
                // placeholder; a re-request just downloads again.
                cancelled = true
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load page $index: ${e.message}", e)
                notifyPageFailed(index, e.message)
            } finally {
                // A rebind landed while this job was in flight and the job
                // ended quietly: re-request, or the page spins forever.
                if (jobs.finish(index, token, cancelled, isStopped)) {
                    onRequest(index)
                }
            }
        }
    }

    override fun onForceRequest(index: Int) {
        // Delete the cached file and re-request. A download-dir page (hybrid)
        // is the download pipeline's to replace (audit 2026-10-06d PERF-01):
        // it is decoded again, and handed over if it is damaged (P4-d).
        val cached = getCacheFile(index)
        if (cached.parentFile == cacheDir && cached.exists()) {
            cached.delete()
        }
        jobs.forget(index)
        onRequest(index)
    }

    override fun onCancelRequest(index: Int) {
        // Sever the in-flight HTTP call; the blocked read throws IOException,
        // which downloadPageToCache converts to PageCancelledException (quiet).
        jobs.cancelCall(index)
    }

    // ==================== Internal ====================

    private fun getCacheFile(index: Int): File =
        resolvePageFile(store, cacheDir, index, pagePaths.get()?.getOrNull(index))

    // Page jobs: per-request tokens, rebinds that arrived while a job ran,
    // the per-page fetch mutex (same-page exclusion across the user-request
    // and preload paths, suspending and cancellable) and the in-flight HTTP
    // calls that stop()/onCancelRequest sever (NET-3). See PageJobs.
    private val jobs = PageJobs()

    /**
     * Download a page to cache if not already cached.
     * Thread-safe: a per-page [Mutex] prevents concurrent downloads of the same page.
     * Delegates the actual download + validation to [ReaderPageCache.downloadToFile].
     */
    @Throws(IOException::class)
    private suspend fun downloadPageToCache(
        index: Int,
        cacheFile: File = getCacheFile(index),
        progressCallback: ReaderPageCache.ProgressCallback? = null,
    ) {
        if (LocalPage.probe(cacheFile)) {
            return // Already cached and sufficiently large
        }

        jobs.mutex(index).withLock {
            if (isStopped) return
            if (LocalPage.probe(cacheFile)) {
                return
            }

            val pagePath = pagePathOf(index)
            if (store?.adoptWarmCachedPage(index, cacheFile) == true) return

            val pageUrl = resolvePageUrl(serverUrl, pagePath)
            val currentPageClient = pageClient
                ?: ServiceRegistry.networkModule.okHttpClient

            var call: Call? = null
            try {
                ReaderPageCache.downloadToFile(
                    currentPageClient, pageUrl, cacheFile, index, progressCallback,
                    onCallCreated = { c ->
                        call = c
                        jobs.track(index, c)
                    },
                    durable = store?.durableWriteFor(cacheFile),
                )
            } catch (e: IOException) {
                throw if (call?.isCanceled() == true || isStopped) PageCancelledException(e) else e
            } finally {
                jobs.untrack(index)
            }
        }
    }

    /** The server path of page [index]; throws while the page list is unknown or out of range. */
    @Throws(IOException::class)
    private fun pagePathOf(index: Int): String {
        val paths = pagePaths.get() ?: throw IOException("Page paths not loaded yet")
        return paths.getOrNull(index) ?: throw IOException("Page index $index out of bounds (size=${paths.size})")
    }

    /** [retried]: the second decode after one refused as sampled too small for its turn. */
    @Throws(IOException::class)
    private suspend fun downloadAndDecodePage(index: Int, retried: Boolean = false) {
        // Fetch -> validate -> decode with one retry for a BAD FILE only; a
        // valid page this device cannot decode fails at once and is kept, and
        // a download-dir page (hybrid) is never deleted for a decode failure
        // (audit 2026-10-06d PERF-01). See PageLoadLoop.
        val result = PageLoadLoop(
            pageFile = { getCacheFile(index) },
            fetch = { file -> downloadPageToCache(index, file) { idx, percent -> notifyPagePercent(idx, percent) } },
            // Decode routed through the bounded decoderDispatcher so a burst
            // of concurrent page requests doesn't blow past the global cap on
            // simultaneous BitmapFactory work.
            decode = { file ->
                withContext(ServiceRegistry.coroutineModule.decoderDispatcher) {
                    FileInputStream(file).use { fis -> Image.decodeResult(fis, false, sampling, sidewaysPredicate(index)) }
                }
            },
            ownedByDownload = { file -> file.parentFile != cacheDir },
            handOverDamaged = { file -> store?.handOverDamagedPage(index, file) == true },
            // On retry, wait 1s for network recovery. Suspending delay: it
            // frees the IO thread and aborts on cancellation (reader exit).
            retryDelay = {
                if (BuildConfig.DEBUG) {
                    Log.w(TAG, "Retry page $index, waiting 1s...")
                }
                delay(RETRY_DELAY_MS)
            },
        ).run()
        when (result) {
            is PageLoadResult.Loaded -> if (!notifyPageSucceed(index, result.value)) {
                val undersampled = !retried && isRefusedAsUnderSampled(index, result.value)
                result.value.recycle()
                // Found to be shown turned while it decoded: decode it again,
                // once, from the page now on disk (plan-straighten §6).
                if (undersampled) return downloadAndDecodePage(index, retried = true)
                // Sampled for a page fit the reader left while it decoded:
                // a quiet cancel, so a page bound meanwhile asks again.
                throw PageCancelledException(IOException("page fit changed"))
            }
            else observe(index)
            is PageLoadResult.Failed -> notifyPageFailed(index, result.failure.message(context))
        }
    }

    /**
     * Preload adjacent pages (download only, no decode).
     * Uses a semaphore to allow [PRELOAD_PARALLELISM] concurrent downloads,
     * utilizing more of the available bandwidth without overloading the server.
     * Pages on disk ahead (once downloaded) and behind also get their header
     * read for two-page pairing ([PageAspectProbe]).
     */
    private fun preloadPages(currentIndex: Int) {
        val paths = pagePaths.get() ?: return
        val count = pagesAhead(PRELOAD_COUNT)
        providerScope?.launch {
            for (i in 1..count) {
                if (isStopped) break
                val preloadIndex = currentIndex + i
                if (preloadIndex >= paths.size) break
                val cached = getCacheFile(preloadIndex)
                if (LocalPage.probe(cached)) {
                    observe(preloadIndex)
                    continue
                }

                launch {
                    preloadSemaphore.acquire()
                    try {
                        if (!isStopped) {
                            downloadPageToCache(preloadIndex)
                            observe(preloadIndex)
                            aspectProbe.probe(preloadIndex, openPageOnDisk)
                            Log.d(TAG, "Preloaded page $preloadIndex")
                        }
                    } catch (e: Exception) {
                        Log.d(TAG, "Preload failed for page $preloadIndex: ${e.message}")
                    } finally {
                        preloadSemaphore.release()
                    }
                }
            }
            // After the downloads are launched, so header reads never delay them.
            aspectProbe.probeAround(currentIndex, paths.size, openPageOnDisk, probeActive, count)
        }
    }

    companion object {
        private const val TAG = "LRRGalleryProvider"

        /**
         * Where page [index] lives on disk. Hybrid mode ([store] set)
         * addresses the download directory by the worker's naming, which
         * needs the server page path for its extension; until the page list
         * is loaded (or outside it) the reader cache is used, which is where
         * every page lives in plain streaming mode.
         */
        internal fun resolvePageFile(
            store: HybridPageStore?,
            cacheDir: File,
            index: Int,
            pagePath: String?,
        ): File = store?.pageFile(index, pagePath) ?: File(cacheDir, "page_$index")
        private const val BUFFER_SIZE = 65536 // 64KB buffer for save()
        private const val PRELOAD_COUNT = 5 // Preload next 5 pages (LAN is fast); 10 while spreads show
        private const val PRELOAD_PARALLELISM = 2 // Concurrent preload downloads
        private const val RETRY_DELAY_MS = 1_000L // 1 second retry delay (suspending)

        /** Bound on the start()-time metadata fetch for progress restore. */
        private const val METADATA_TIMEOUT_MS = 3_000L
    }
}

/**
 * Wraps an IOException caused by deliberate call cancellation
 * (stop()/onCancelRequest) so the request path can go quiet instead of
 * surfacing a page-error placeholder (NET-3).
 */
private class PageCancelledException(cause: IOException) : IOException(cause)
