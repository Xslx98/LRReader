/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.lanraragi.reader.reading

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.lanraragi.framework.lib.glgallery.GalleryProvider
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.reader.DeviceMemory
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRArchiveApi
import com.lanraragi.reader.client.api.LRRTankoubonApi
import com.lanraragi.reader.diagnostics.DiagLog
import com.lanraragi.reader.domain.ReaderChapterList
import com.lanraragi.reader.settings.ReadingSettings
import com.lanraragi.reader.server.ServerCapabilityCache
import com.lanraragi.reader.storage.StorageFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume

/**
 * DiagLog tag of the reading-position trace (open, resolve, jump, saves). It
 * lands in "Share diagnostics", so a position that does not come back on a
 * user's device can be followed without a debug build.
 */
internal const val DIAG_TAG = "Progress"

abstract class GalleryProvider2 : GalleryProvider(DeviceMemory.readerCacheBytes()) {

    @Volatile
    private var galleryViewAttached = CompletableDeferred<GalleryView>()

    /** Optional reference to GalleryView for async page navigation. */
    @Volatile
    var galleryView: GalleryView? = null
        set(value) {
            field = value
            if (value != null) galleryViewAttached.complete(value)
        }

    /**
     * Takes the page decoded before the reader opened (ReaderPageCache's
     * warm slot) for [arcid]:[page], waiting up to [PROVIDER_WARM_AWAIT_MS]
     * for a warm still decoding, and publishes it. One sampled for a page fit
     * that has changed since (#198), or located before the pages were
     * remapped, is released, not cached: the page's first
     * bind decodes it again. The slot is index-matched, so a slot for another
     * page stays for that page's consume. [label] tells the call sites apart
     * in the `[PROGRESS]` log. False when there was no matching page or it
     * was refused; after stop() the page is taken and released (true).
     */
    protected suspend fun consumeWarmSlot(arcid: String, page: Int, label: String, logTag: String): Boolean {
        val image = ReaderPageCache.consumeDecodedPage(arcid, page, awaitInflightWarmMs = PROVIDER_WARM_AWAIT_MS)
            ?: return false
        Log.i(logTag, "[PROGRESS] decoded slot HIT$label for page=$page")
        if (notifyPageSucceed(page, image)) return true
        Log.i(logTag, "[PROGRESS] decoded slot refused (stale fit or remapped pages)$label for page=$page")
        image.recycle()
        return false
    }

    /** Pages to download ahead of the reader, for the pages on screen now (see the companion's pagesAhead). */
    protected fun pagesAhead(single: Int): Int =
        pagesAhead(single, galleryView?.currentSpreadParity ?: GalleryView.PARITY_UNKNOWN)

    /**
     * The [galleryView], waiting up to [timeoutMs] for the reader to attach
     * it. GalleryActivity starts the provider before it builds the view, so a
     * fast start (warm page cache, LAN server) reaches its start-position
     * jump first; reading the field then skipped the jump and lost the saved
     * page and scroll fraction.
     */
    @Suppress("RedundantSuspendModifier") // false positive: detekt does not resolve withTimeoutOrNull as suspend
    protected suspend fun awaitGalleryView(timeoutMs: Long = GALLERY_VIEW_ATTACH_TIMEOUT_MS): GalleryView? =
        galleryView ?: withTimeoutOrNull(timeoutMs) { galleryViewAttached.await() }

    /**
     * Suspend until the GL render thread fires a one-shot idle barrier
     * scheduled via [postBarrierAfterPendingNotifications]. The barrier is
     * appended after any NotifyTask currently in the GLRoot's idle queue,
     * so resumption is guaranteed to happen STRICTLY AFTER the most
     * recently enqueued onDataChanged has been dispatched.
     */
    @Suppress("RedundantSuspendModifier") // false positive: detekt does not resolve suspendCancellableCoroutine as suspend
    protected suspend fun awaitGlIdleBarrier() = suspendCancellableCoroutine<Unit> { cont ->
        postBarrierAfterPendingNotifications {
            if (cont.isActive) cont.resume(Unit)
        }
    }

    // ==================== Lifecycle ====================

    /**
     * Where the provider's session stands, as one value. [size], [getError]
     * and every "has the reader closed" check read it; subclasses move it with
     * [markReady] / [markFailed], the base class with [start] / [stop].
     */
    sealed interface Lifecycle {
        /** What [size] reports in this state. */
        val size: Int

        /** Constructed, [start] not called yet. */
        data object Idle : Lifecycle {
            override val size: Int get() = STATE_WAIT
        }

        /** [start] ran; the page count is not known yet. */
        data object Starting : Lifecycle {
            override val size: Int get() = STATE_WAIT
        }

        /** [count] pages to show. A provider whose count changes (a tank's members) re-enters it. */
        data class Ready(val count: Int) : Lifecycle {
            override val size: Int get() = count
        }

        /** The session cannot show pages; [message] is the inline error. */
        data class Error(val message: String) : Lifecycle {
            override val size: Int get() = STATE_ERROR
        }

        /**
         * [stop] ran; terminal. Keeps the [size] and [error] the reader last
         * saw, so a frame drawn during teardown does not change what it shows.
         */
        data class Stopped(override val size: Int, val error: String? = null) : Lifecycle

        /** The state after [start]. */
        fun started(): Lifecycle = if (this == Idle) Starting else this

        /** The state once [count] pages are known; ignored before start and once failed or stopped. */
        fun ready(count: Int): Lifecycle = when (this) {
            Starting, is Ready -> Ready(count)
            else -> this
        }

        /** The state after a failure to load; ignored once failed or stopped. */
        fun failed(message: String): Lifecycle = when (this) {
            is Stopped, is Error -> this
            else -> Error(message)
        }

        /** The state after [stop]. */
        fun stopped(): Lifecycle = this as? Stopped ?: Stopped(size, (this as? Error)?.message)
    }

    private val lifecycleRef = AtomicReference<Lifecycle>(Lifecycle.Idle)

    /** The session's [Lifecycle]. */
    val lifecycle: Lifecycle get() = lifecycleRef.get()

    /** [stop] ran: background work must not request, publish or save anything more. */
    protected val isStopped: Boolean get() = lifecycleRef.get() is Lifecycle.Stopped

    /** [count] pages are known (again). Publish what they need first, then call this, then notifyDataChanged. */
    protected fun markReady(count: Int) {
        lifecycleRef.updateAndGet { it.ready(count) }
    }

    /** The session failed with the inline error [message]; call notifyDataChanged after it. */
    protected fun markFailed(message: String) {
        lifecycleRef.updateAndGet { it.failed(message) }
    }

    final override fun size(): Int = lifecycleRef.get().size

    final override fun getError(): String? = when (val state = lifecycleRef.get()) {
        is Lifecycle.Error -> state.message
        is Lifecycle.Stopped -> state.error
        else -> null
    }

    // ==================== Start position ====================

    private val restoreRef = AtomicReference(RestoreState())

    /** The start position and whether the restore may still move it (see [RestoreState]). */
    protected val restore: RestoreState get() = restoreRef.get()

    /** Applies [step] to [restore] atomically, from whichever thread. */
    protected fun updateRestore(step: (RestoreState) -> RestoreState): RestoreState = restoreRef.updateAndGet(step)

    /** Short name in this provider's DiagLog lines ("lrr", "dir", ...). */
    protected open val diagName: String get() = "reader"

    /**
     * Explicit start page from the launch intent (KEY_PAGE, e.g. a
     * thumbnail-grid tap), or -1 when the provider's own saved progress
     * decides. Providers use it ([RestoreState.entryPage]) to warm / consume
     * the decoded slot for the page the reader will actually land on,
     * instead of the SP-saved one (a thumbnail tap to a far page otherwise
     * always missed the warm and replayed the open fade-in).
     */
    var initialPageOverride: Int
        get() = restoreRef.get().override
        set(value) {
            updateRestore { it.copy(override = value) }
        }

    /** The reader reports every touch and key event here (Activity.onUserInteraction). */
    fun onUserInteraction() {
        updateRestore { it.interacted() }
    }

    override fun start() {
        // Before the first decode: a recognised sideways spread is sampled turned.
        setStraightenSideways(ReadingSettings.getStraightenSideways())
        super.start()
        lifecycleRef.updateAndGet { it.started() }
        updateRestore { it.started() }
    }

    // ==================== Page orientations ====================

    /**
     * The archive page [index] belongs to, for [PageOrientationStore]: its
     * source profile, arcid and page there; null keeps what the reader asks
     * for the page for this session only (a bare directory).
     */
    protected open fun orientationHomeOf(index: Int): PageHome? = null

    /** A page in its own archive: see [orientationHomeOf]. */
    data class PageHome(val profileId: Long, val arcid: String, val page0: Int)

    /**
     * Keeps what the reader asks for each page in [store] from now on, under
     * [orientationHomeOf]. Written in place, on the render thread: the store
     * applies to memory at once and to disk in the background, so a restore
     * right after (a tank remap) already reads the new state.
     */
    protected fun keepPageOrientations(store: PageOrientationStore) {
        orientationListener = OrientationListener { index, rotation, unsplit ->
            val home = orientationHomeOf(index) ?: return@OrientationListener
            store.put(home.profileId, home.arcid, home.page0, rotation, unsplit)
        }
    }

    /**
     * For a provider over one archive, page for page: restores its pages
     * from the store, then keeps what the reader asks for them.
     */
    protected fun keepArchiveOrientations(context: Context, profileId: Long, arcid: String) {
        val store = PageOrientationStore.of(context)
        restorePageOrientations(store, profileId, arcid) { it }
        keepPageOrientations(store)
    }

    /**
     * Restores the pages of ([profileId], [arcid]) kept in [store], at the
     * index [indexOf] gives each of its pages (null: not in this session).
     */
    protected fun restorePageOrientations(
        store: PageOrientationStore,
        profileId: Long,
        arcid: String,
        indexOf: (Int) -> Int?,
    ) {
        for ((page0, state) in store.read(profileId, arcid)) {
            val index = indexOf(page0) ?: continue
            setPageOrientation(index, state.rotation, state.unsplit)
        }
    }

    private val chapterList = MutableStateFlow(ReaderChapterList())

    /** The session's chapters; empty (no entry point) unless the provider publishes some. */
    val chapters: StateFlow<ReaderChapterList> = chapterList.asStateFlow()

    protected fun publishChapters(list: ReaderChapterList) {
        chapterList.value = list
    }

    /** The chapter list was opened: a provider that loads chapters lazily starts now. */
    open fun requestChapters() {}

    /** The reading position: the saved page until the reader reports one, then the page on screen. */
    fun getStartPage(): Int = restoreRef.get().startPage

    // ==================== Progress ====================

    /** Where a read page is reported beyond the local save. */
    sealed interface ProgressTarget {
        /** A plain archive: the server's archive progress, queued in [ArchiveProgressOutbox] while it fails. */
        data class Archive(val arcid: String) : ProgressTarget

        /** A tank read as one book: the server's tank progress; [TankProgress] holds the page not yet sent. */
        data class Tank(val context: Context, val profileId: Long, val tankId: String) : ProgressTarget
    }

    /** Where this session's pages are reported; null = local only. First read on a page report, after construction. */
    protected open val progressTarget: ProgressTarget? get() = null

    /** The base URL to report progress to (null: none, the report is dropped). Called off the main thread. */
    protected open suspend fun progressServerUrl(): String? = null

    /** Serialized + conflated server progress sync (app-scoped, survives [stop]). */
    private val progressSyncer by lazy {
        ReadingProgressSyncer(ServiceRegistry.coroutineModule.ioScope, ::sendProgress)
    }

    private suspend fun sendProgress(page0: Int) {
        val target = progressTarget ?: return
        val url = progressServerUrl() ?: run {
            // No server to report to: the outbox retries once the profile resolves.
            if (target is ProgressTarget.Tank) TankProgress.markFailed(target.context, target.profileId, target.tankId)
            return
        }
        val client = ServiceRegistry.networkModule.okHttpClient
        when (target) {
            is ProgressTarget.Archive -> ArchiveProgressOutbox.tracked(url, target.arcid, page0) {
                LRRArchiveApi.updateProgress(client, url, target.arcid, page0 + 1, ServerCapabilityCache.tracksProgress(url))
            }
            is ProgressTarget.Tank -> {
                TankProgress.markSending(target.context, target.profileId, target.tankId, page0)
                try {
                    LRRTankoubonApi.updateTankProgress(client, url, target.tankId, page0 + 1, ServerCapabilityCache.tracksProgress(url))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // TankProgressOutbox pushes it there once the server is reachable.
                    TankProgress.markFailed(target.context, target.profileId, target.tankId)
                    throw e
                }
                TankProgress.markSynced(target.context, target.profileId, target.tankId, page0)
            }
        }
    }

    /**
     * The reader shows [page0] (0-indexed); the single entry for a read page.
     * It updates the start position (and decides whether this was the user's
     * navigation), saves the page locally within a second, and reports it to
     * the [progressTarget], serialized and conflated so the last page of a
     * fast-flip burst is what the server ends up with.
     */
    fun onPageRead(page0: Int) {
        val before = restoreRef.getAndUpdate { it.pageShown(page0) }
        if (page0 != before.baseline && !before.userNavigated) {
            DiagLog.i(
                DIAG_TAG,
                if (before.userInteracted) {
                    "$diagName navigated page=$page0 baseline=${before.baseline}"
                } else {
                    "$diagName index $page0 without user input (baseline=${before.baseline})"
                },
            )
        }
        saveLocalProgressSoon(page0)
        val target = progressTarget ?: return
        if (target is ProgressTarget.Tank) TankProgress.markPending(target.context, target.profileId, target.tankId, page0)
        progressSyncer.submit(page0)
    }

    /**
     * Persist the intra-page scroll fraction (0.0 ~ 1.0) of [page] for this
     * archive. Local-only: no server sync. Default no-op for
     * providers that don't track per-archive history.
     */
    open fun putScrollFraction(page: Int, fraction: Float) {}

    private val deferredLocalSave = DeferredProgressSave { page ->
        DiagLog.i(DIAG_TAG, "save page=$page")
        writeLocalProgress(page)
    }

    /** Writes the local reading position [page]; [saveLocalProgressSoon] calls it at most once a second. */
    protected open fun writeLocalProgress(page: Int) {}

    /** Records [page] as the local reading position, written within a second (audit 2026-10-13 PERF-10). */
    private fun saveLocalProgressSoon(page: Int) = deferredLocalSave.submit(page)

    /** Writes a recorded local position now: the reader is pausing or the provider stopping. */
    fun flushLocalProgress() = deferredLocalSave.flush()

    /**
     * Drops the GalleryView, including the one a completed attach wait holds:
     * the progress sync can keep this provider alive past the reader's
     * onDestroy (Neon audit 2026-12-10 A2).
     */
    override fun stop() {
        flushLocalProgress()
        super.stop()
        galleryView = null
        galleryViewAttached = CompletableDeferred()
        lifecycleRef.updateAndGet { it.stopped() }
    }

    /**
     * @return without extension
     */
    abstract fun getImageFilename(index: Int): String

    abstract fun save(index: Int, file: StorageFile): Boolean

    /**
     * @param filename without extension
     */
    abstract fun save(index: Int, dir: StorageFile, filename: String): StorageFile?

    companion object {
        /** How long a start-position jump waits for the reader to attach its GalleryView. */
        private const val GALLERY_VIEW_ATTACH_TIMEOUT_MS = 5_000L

        /**
         * Bound on how long [consumeWarmSlot] waits for an in-flight warm to
         * land in the slot before the page takes the regular decode path:
         * about a typical LRR decode (~280 ms including LAN bytes) and twice
         * a typical Dir warm (~130 ms). A slower warm is better skipped than
         * waited on.
         */
        internal const val PROVIDER_WARM_AWAIT_MS: Long = 300L

        /**
         * Pages to download ahead: [single] for single pages, twice as many
         * while two-page spreads are on screen ([spreadParity] known), since
         * each turn moves two pages on. Downloaded bytes only; decoding is
         * unchanged.
         */
        internal fun pagesAhead(single: Int, spreadParity: Int): Int =
            if (spreadParity == GalleryView.PARITY_UNKNOWN) single else single * 2

        /** SharedPreferences name for local reading progress storage. */
        internal const val SP_READING_PROGRESS = LocalReadingProgress.PREFS

        /**
         * Save reading progress locally (0-indexed page number) with timestamp,
         * per server profile ([LocalReadingProgress], audit C37).
         * @param arcid Archive identifier
         * @param page 0-indexed current page
         * @param profileId the archive's source profile
         *   ([LocalReadingProgress.sourceProfile]); defaults to the active one
         */
        @JvmStatic
        fun saveReadingProgress(
            ctx: Context,
            arcid: String,
            page: Int,
            profileId: Long = LocalReadingProgress.profileId(),
        ) {
            LocalReadingProgress.save(ctx, arcid, page, System.currentTimeMillis() / 1000L, profileId)
            ReadingProgressTracker.setProgress(profileId, arcid, page)
        }

        /** Archive-count cap for the reading_progress store (2 keys each). */
        internal const val MAX_PROGRESS_ENTRIES = LocalReadingProgress.MAX_ENTRIES

        /** Entries kept after a trim (hysteresis so trims stay rare). */
        internal const val TRIM_TARGET = LocalReadingProgress.TRIM_TARGET

        /** See [LocalReadingProgress.trim]; [activeKey] is never pruned. */
        @JvmStatic
        internal fun maybeTrimReadingProgress(prefs: SharedPreferences, activeKey: String) =
            LocalReadingProgress.trim(prefs, activeKey)

        /**
         * Load reading progress from local storage for [profileId] (default:
         * the active server profile; see [LocalReadingProgress.load]).
         * @return 0-indexed page number, or 0 if not found
         */
        @JvmStatic
        fun loadReadingProgress(
            ctx: Context,
            arcid: String,
            profileId: Long = LocalReadingProgress.profileId(),
        ): Int = LocalReadingProgress.load(ctx, arcid, profileId)

        /**
         * Load the timestamp (epoch seconds) of the last local progress save.
         * @return epoch seconds, or 0 if not found
         */
        @JvmStatic
        fun loadReadingTimestamp(
            ctx: Context,
            arcid: String,
            profileId: Long = LocalReadingProgress.profileId(),
        ): Long = LocalReadingProgress.loadTimestamp(ctx, arcid, profileId)

        /**
         * Remove the local progress save for [arcid] — both the page key and
         * the timestamp key (a surviving `_ts` would make page 0 look like a
         * real save) — and push the no-progress sentinel into
         * [ReadingProgressTracker] so detail-page observers refresh.
         * Part of the "reset reading progress" flow, which passes the
         * download's own source [profileId] (audit 2026-10-06 C37).
         */
        @JvmStatic
        fun clearReadingProgress(ctx: Context, arcid: String, profileId: Long = LocalReadingProgress.profileId()) {
            LocalReadingProgress.clear(ctx, arcid, profileId)
            ReadingProgressTracker.clearProgress(profileId, arcid)
        }
    }
}
