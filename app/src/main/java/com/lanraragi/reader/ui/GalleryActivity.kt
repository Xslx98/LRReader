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

package com.lanraragi.reader.ui

import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.lanraragi.reader.ui.reader.attachVisibleReader
import com.lanraragi.reader.BuildConfig
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.settings.GuideSettings
import com.lanraragi.reader.reading.ReaderLayout
import com.lanraragi.reader.reading.ReadingDirections
import com.lanraragi.reader.settings.ReadingSettings
import com.lanraragi.reader.event.AppEventBus
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.reading.ForegroundReading
import com.lanraragi.reader.reading.GalleryProvider2
import com.lanraragi.reader.reading.LRRGalleryProvider
import com.lanraragi.reader.reading.NextArchiveResolver
import com.lanraragi.reader.reading.ReadingSessionTracker
import com.lanraragi.reader.ui.reader.GalleryImageOperations
import com.lanraragi.reader.ui.reader.GalleryInputHandler
import com.lanraragi.reader.ui.reader.GalleryMenuHelper
import com.lanraragi.reader.ui.reader.GallerySliderController
import com.lanraragi.reader.ui.reader.ReaderChaptersController
import com.lanraragi.reader.ui.reader.ReaderChromeController
import com.lanraragi.reader.ui.reader.ReaderContinuationController
import com.lanraragi.reader.ui.reader.ReaderGalleryViews
import com.lanraragi.reader.ui.reader.ReaderInputRouter
import com.lanraragi.reader.ui.reader.ReaderLaunch
import com.lanraragi.reader.ui.reader.ReaderPageHost
import com.lanraragi.reader.ui.reader.ReaderReturnController
import com.lanraragi.reader.ui.reader.ReaderSessionSetup
import com.lanraragi.reader.ui.reader.ReaderStampsCoordinator
import com.lanraragi.reader.ui.reader.ReaderTopBar
import com.lanraragi.reader.reading.TankoubonProgressSync
import com.lanraragi.reader.ui.scene.download.DownloadsScene
import com.lanraragi.reader.widget.GalleryGuideView
import com.lanraragi.reader.widget.ReversibleSeekBar
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.framework.lib.glgallery.PageShown
import androidx.core.util.Pools
import com.lanraragi.framework.util.ViewUtils
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.launch
import com.lanraragi.framework.scene.BackDispatch

class GalleryActivity : BaseActivity(), GalleryView.Listener,
    GalleryInputHandler.Callback, GalleryMenuHelper.SettingsCallback, ReaderTopBar.Callback {

    companion object {
        const val ACTION_DIR = "dir"
        const val ACTION_LRR = "lrr"

        /** Whole-tankoubon composite session (see TankGalleryProvider). */
        const val ACTION_TANK = "tank"

        const val KEY_ACTION = "action"

        /** Parcelable [com.lanraragi.reader.reading.TankSessionSeed] for [ACTION_TANK]. */
        const val KEY_TANK_SEED = "tank_seed"
        const val KEY_FILENAME = "filename"
        /**
         * ACTION_LRR only: absolute path of a partial local download for this
         * archive. Puts [LRRGalleryProvider] in hybrid mode — read landed
         * pages from the download directory, write fetched ones back there.
         */
        const val KEY_DOWNLOAD_DIR = "download_dir"
        const val KEY_ARCHIVE = "archive"

        /** onBackPressed result-extra carrying the (possibly mutated) archive back to the launching scene. */
        const val EXTRA_RESULT_ARCHIVE = "result_archive"
        const val DATA_IN_EVENT = "data_in_event"
        const val KEY_PAGE = "page"
        const val KEY_CURRENT_INDEX = "current_index"
        const val KEY_PENDING_SAVE_FILE = "pending_save_file"

        // NotifyTask keys
        private const val NOTIFY_KEY_SIZE = 1
        private const val RECORD_PROGRESS = 1
        private const val NOTIFY_KEY_CURRENT_INDEX = 2
        private const val NOTIFY_KEY_TAP_SLIDER_AREA = 3
        private const val NOTIFY_KEY_TAP_MENU_AREA = 4
        private const val NOTIFY_KEY_TAP_ERROR_TEXT = 5
        private const val NOTIFY_KEY_PAGE_TRANSFORMS = 7
        private const val NOTIFY_KEY_CURRENT_SPREAD = 8
        private const val NOTIFY_KEY_JUMP_LANDED = 9
        private const val NOTIFY_KEY_CURRENT_SPLIT = 10
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private val mLaunch = ReaderLaunch()
    private var precheck: kotlinx.coroutines.Job? = null
    private var trackingSlider = false

    private fun approachingEnd(page: Int) {
        val cursor = mLaunch.cursor ?: return
        if (trackingSlider || !ReadingDirections.nearEnd(page, mGalleryProvider?.size() ?: 0)) {
            precheck?.cancel()
            precheck = null
            return
        }
        if (precheck?.isActive == true) return
        val module = ServiceRegistry.coroutineModule
        precheck = lifecycleScope.launch(module.ioDispatcher) {
            com.lanraragi.reader.util.suspendRunCatching { ServiceRegistry.dataModule.readingDirections?.queued(cursor) }
                .onFailure { android.util.Log.w("Directions", "Queue precheck failed") }
        }
    }

    private val movement = com.lanraragi.reader.reading.ShelfMovement(
        mainHandler, { com.lanraragi.reader.dao.ShelfStore.eventTime() },
    ) { page, fraction, at ->
        if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) approachingEnd(page)
        com.lanraragi.reader.reading.ReadingHistoryRecorder.default.moved(
            mLaunch.archive, mLaunch.tankSeed, mGalleryProvider?.size() ?: 0, page, fraction, at,
        )
    }

    override fun onReadingMovement(index: Int, fraction: Float, atEnd: Boolean) = movement.record(index, fraction, atEnd)

    // The page in the saved state this instance was created from; -1 without one.
    // The visible spread can re-anchor without a page turn. Only reading
    // progress owns the session end, lock resume and saved source position.
    @Volatile
    private var readPage = -1
    private var mSavedIndex = -1
    private val mReadingSession = ReadingSessionTracker()

    private var directionState: Bundle? = null
    private var suggestion: com.lanraragi.reader.ui.reader.DirectionSuggestion? = null
    private var transientDirection: Int? = null
    private var bookSettings: com.lanraragi.reader.ui.reader.ReaderBookSettings? = null
    private val mPageHost = ReaderPageHost(this)
    private val mGalleryView: GalleryView?
        get() = mPageHost.galleryView
    private var mGalleryProvider: GalleryProvider2? = null


    private val mChrome = ReaderChromeController(this)

    private var canFinish = false

    private fun showSize(size: Int) {
        mSliderController.size = size
        if (!restoreShelf || size <= 0) return
        restoreShelf = false
        val offset = mLaunch.shelfOffset ?: return
        if (mGalleryProvider?.canRestoreShelf() == true) {
            mGalleryView?.setCurrentPageScrollFraction(mLaunch.page.coerceIn(0, size - 1), offset)
        }
    }

    private val queueReader by lazy { com.lanraragi.reader.ui.reader.ShelfReader(this, this, true) }
    private var restoreShelf = true
    private var mContinuation: ReaderContinuationController? = null

    private var mTankProgress: TankoubonProgressSync? = null

    private var mChapters: ReaderChaptersController? = null

    private var mReturn: ReaderReturnController? = null

    private val mStampsCoordinator = ReaderStampsCoordinator(this) { mGalleryView }

    // --- Extracted helpers ---
    private val mInputHandler = GalleryInputHandler(this)
    private val mInputRouter = ReaderInputRouter(mInputHandler) { mContinuation }
    private val mSliderController = GallerySliderController()
    private val mImageOps = GalleryImageOperations(this)

    private val mNotifyTaskPool = Pools.SynchronizedPool<NotifyTask>(3)

    override fun getThemeResId(theme: Int): Int = when (theme) {
        AppearanceSettings.THEME_DARK -> R.style.AppTheme_Gallery_Dark
        else -> R.style.AppTheme_Gallery
    }

    // ======== Provider factory ========

    private fun buildProvider() {
        if (mGalleryProvider != null) {
            return
        }

        mGalleryProvider = mLaunch.createProvider(this)
        // KEY_PAGE override (e.g. a detail-page thumbnail tap) so the
        // provider warms / consumes the decoded slot for the page the
        // reader actually opens on. -1 = use saved progress.
        mGalleryProvider?.initialPageOverride = mLaunch.page
        mGalleryProvider?.shelfEntry = mLaunch.shelfOffset != null
    }

    // ======== Sticky event ========

    private fun consumeStickyGalleryEvent() {
        if (mGalleryProvider != null) {
            return
        }
        val cache = AppEventBus.galleryActivityEvent.replayCache
        if (cache.isNotEmpty()) {
            val event = cache[cache.size - 1]
            mLaunch.archive = event.archive
            mLaunch.page = event.pagePosition
            buildProvider()
        }
    }

    // ======== Lifecycle ========

    private fun onInit() {
        val intent = intent ?: run {
            canFinish = true
            return
        }

        val onEvent = mLaunch.readIntent(intent)
        if (!onEvent) {
            canFinish = true
        }
        buildProvider()
        ReaderSessionSetup.recordHistory(mLaunch.archive, mLaunch.tankSeed)
    }

    private fun onRestore(savedInstanceState: Bundle) {
        mSliderController.currentIndex = savedInstanceState.getInt(KEY_CURRENT_INDEX)
        mLaunch.restore(savedInstanceState, mSliderController.currentIndex, intent)
        mImageOps.pendingSaveFileName = savedInstanceState.getString(KEY_PENDING_SAVE_FILE)
        buildProvider()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        mLaunch.save(outState)
        outState.putLong(ReadingDirections.TOKEN, intent.getLongExtra(ReadingDirections.TOKEN, 0L))
        (bookSettings?.directionSession?.save() ?: directionState)?.let { outState.putBundle(ReadingDirections.STATE, it) }
        outState.putInt(KEY_CURRENT_INDEX, readPage.takeIf { it >= 0 } ?: mLaunch.page)
        outState.putString(KEY_PENDING_SAVE_FILE, mImageOps.pendingSaveFileName)
        mReturn?.save(outState)
    }

    /**
     * singleTask (AndroidManifest): a launch that arrives while this
     * instance is alive lands here instead of onCreate — previously it
     * was silently dropped and the old archive/page just came to the
     * foreground (RD-7). Re-initializing in place would require a full
     * provider/GL teardown, so reuse the continuation pattern instead
     * (see [launchNextArchive]): mark this instance finishing, then
     * launch a fresh instance carrying the new intent through the
     * proven cold-start path.
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        finish()
        startActivity(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        if (ReadingSettings.getReadingFullscreen()) {
            mChrome.applyFullscreenWindowFlags()
        } else {
            mChrome.showSystemBarsLeftByFullscreen()
        }
        // Read before super.onCreate, which may hand off to the lock screen.
        intent?.let { ReadingDirections.restoreToken(it, savedInstanceState) }
        directionState = savedInstanceState?.getBundle(ReadingDirections.STATE) ?: intent?.getBundleExtra(ReadingDirections.STATE)
        mSavedIndex = savedInstanceState?.getInt(KEY_CURRENT_INDEX, -1) ?: -1
        super.onCreate(savedInstanceState)
        // Locked: BaseActivity handed off to the lock screen (this intent is
        // stashed to resume after unlock). Build nothing.
        if (isFinishing) return
        intent?.let { ReadingDirections.mark(it) }
        onBackPressedDispatcher.addCallback(this, backCallback)
        // StrictMode policies are installed app-wide (debug only) in
        // LRReaderApplication. The block that used to sit here installed an EMPTY
        // VmPolicy (detectFileUriExposure() was called after build()) — a
        // no-op that also cleared any inherited policy, in release too.

        // Register "Save To" ActivityResultLauncher (must be done before onStart)
        mImageOps.saveToLauncher = registerForActivityResult(
            ActivityResultContracts.StartActivityForResult(),
            mImageOps::handleSaveToResult
        )

        if (savedInstanceState == null) {
            onInit()
        } else {
            onRestore(savedInstanceState)
        }
        consumeStickyGalleryEvent()
        val book = mLaunch.pairingKey()
        val repo = if (book == null) null else ServiceRegistry.dataModule.bookPreferences
        if (book == null || book.first <= 0 || repo == null) {
            transientDirection = ReadingDirections.transientValue(intent, directionState)
            attachReader(savedInstanceState)
        } else {
            val key = com.lanraragi.reader.dao.BookKey(book.first, mLaunch.tankSeed != null, book.second)
            val session = com.lanraragi.reader.ui.reader.ReaderBookSettings(key, repo, this, lifecycleScope)
            bookSettings = session
            lifecycleScope.launch {
                session.load()
                ServiceRegistry.dataModule.readingDirections?.let { directions ->
                    val mapping = directions.mapping()
                    if (!mapping.enabled) return@let
                    val request = directions.request(
                        key, mLaunch.archive, mLaunch.filename, mLaunch.tankSeed,
                        intent.getLongExtra(ReadingDirections.TOKEN, 0L),
                        intent.getLongExtra(ReadingDirections.DEADLINE, 0L),
                        lookup = when {
                            directionState != null -> ReadingDirections.Lookup.RESTORE
                            !session.needsEvidence(mapping) -> ReadingDirections.Lookup.SKIP
                            else -> ReadingDirections.Lookup.LAUNCH
                        },
                    )
                    session.bindDirection(request, directions.launch, mapping, directionState)
                    observePages(directions, request, session)
                }
                lifecycle.attachVisibleReader { resumed ->
                    if (!isFinishing) {
                        attachReader(savedInstanceState)
                        if (resumed) mPageHost.onResume()
                    }
                }
            }
        }
    }

    private fun observePages(
        directions: ReadingDirections,
        request: com.lanraragi.reader.reading.DirectionRequest,
        session: com.lanraragi.reader.ui.reader.ReaderBookSettings,
    ) {
        val provider = mGalleryProvider as? LRRGalleryProvider
        if (provider != null) {
            provider.shouldObserve = { session.collectPages }
            provider.evidence = directions.Natural(request) { type ->
                mainHandler.post {
                    if (mGalleryProvider === provider && !isFinishing) {
                        session.learned(com.lanraragi.reader.reading.DirectionEvidence(type))
                    }
                }
            }
        }
    }

    private fun effective(base: ReaderLayout = ReaderLayout.defaults()) =
        bookSettings?.resolve(base) ?: transientDirection?.let { base.copy(direction = it) } ?: base

    private fun attachReader(savedInstanceState: Bundle?) {
        onCreateView(savedInstanceState)

        // End-of-book continuation. The scrim only exists once onCreateView
        // reached setContentView(R.layout.activity_gallery) — it is absent on
        // the GL-fallback layout and on the finish-early (no provider) path,
        // hence the nullable lookup. Runs after both init paths (intent /
        // sticky event) so mLaunch.archive is final here.
        findViewById<View>(R.id.continuation_scrim)?.let { scrim ->
            mContinuation = ReaderContinuationController(
                root = scrim,
                scope = lifecycleScope,
                resolver = NextArchiveResolver(ServiceRegistry.networkModule.okHttpClient),
                launchNext = { next -> launchNextArchive(next) },
            )
            if (mLaunch.cursor == null) mLaunch.archive?.let { mContinuation?.setCurrentArchive(it.arcid) }
        }

        // Tank-level progress sync. Deliberately outside the scrim block: a
        // GL-fallback layout without the continuation overlay must still sync
        // tank progress.
        mLaunch.archive?.let { mTankProgress = TankoubonProgressSync(it.arcid) }

        // Stamp overlay. mLaunch.archive is final here (see the continuation-block
        // comment above).
        mStampsCoordinator.setUp(lifecycleScope, mLaunch.archive, mLaunch.tankSeed, mGalleryProvider)

        // The result goes back however the reader is left, so a plain back can
        // stay with the system (cross-activity predictive back preview).
        setResult(DownloadsScene.LOCAL_GALLERY_INFO_CHANGE, readerResult())
        // Placement mode and the continuation panel show or hide views, so a
        // layout pass is where back starts or stops being ours.
        window.decorView.viewTreeObserver.addOnGlobalLayoutListener(updateBackCallback)
        updateBackCallback.onGlobalLayout()
    }

    private fun readerResult(): Intent = Intent().putExtra(EXTRA_RESULT_ARCHIVE, mLaunch.archive)

    private fun onCreateView(savedInstanceState: Bundle?) {
        val galleryProvider = mGalleryProvider ?: run {
            if (canFinish) finish()
            return
        }
        val layout = effective()
        galleryProvider.configureSampling(layout.sampling)
        galleryProvider.setStraightenSideways(layout.turnSideways)
        galleryProvider.start()

        // Get start page
        val startPage: Int = if (savedInstanceState == null || mSliderController.currentIndex < 0) {
            if (mLaunch.page >= 0) mLaunch.page else galleryProvider.getStartPage()
        } else {
            mSliderController.currentIndex
        }

        if (!ReaderGalleryViews.isEglAvailable()) {
            galleryProvider.stop()
            showGlFallbackView()
            return
        }

        setContentView(R.layout.activity_gallery)
        mPageHost.pairingKey = mLaunch.pairingKey()
        val galleryView = mPageHost.attach(galleryProvider, this, startPage, layout, mInputRouter::onGenericMotion) {
            mGalleryProvider?.let { postNotify(NOTIFY_KEY_SIZE, it.size()) }
        }

        if (mSavedIndex >= 0) galleryView.setCurrentPage(startPage)

        // Setup helpers
        mInputHandler.galleryView = galleryView
        mImageOps.galleryProvider = galleryProvider
        mImageOps.archive = mLaunch.archive
        // Tank sessions keep mLaunch.archive null (composite reader invariant); an
        // archive session always has one, including downloaded copies read
        // offline. A bare directory session has no server to write to.
        mImageOps.coverTarget = mLaunch.tankSeed?.let {
            GalleryImageOperations.CoverTarget.Tank(it.tankId, it.profileId)
        } ?: mLaunch.archive?.let {
            GalleryImageOperations.CoverTarget.Archive(it.arcid, it.serverProfileId)
        }

        mChrome.setUpSystemUi()
        val progress = mChrome.bindHeader()

        mChrome.bindSlider(mSliderController, mInputHandler, progress)
        val memberTitleAt: (Int) -> String? = { page0 -> mLaunch.tankMemberTitle(mGalleryProvider, page0) }
        mChrome.bindTopBar(
            mSliderController, this, mLaunch.displayTitle(),
            memberTitleAt,
        ) { mPageHost.isSpreadShown }
        mChapters = ReaderChaptersController(
            this, galleryProvider, { mSliderController.lastShownIndex }, mImageOps::applyImmersiveToDialog
        ).also {
            it.bind(ViewUtils.requireView(this, R.id.reader_top_bar_toc), mSliderController::hideMenu)
        }
        mReturn = ReaderReturnController(
            ViewUtils.requireView(this, R.id.reader_return) as TextView,
            ViewUtils.requireView(this, R.id.seek_bar) as ReversibleSeekBar,
            memberTitleAt,
        ) { point -> mPageHost.showPage(point.page0, point.fraction) }.also { it.restore(savedInstanceState) }
        if (ReadingDirections.AVAILABLE) {
            val chrome = mSliderController.onMenuVisibilityChanged
            mSliderController.onMenuVisibilityChanged = { visible ->
                if (!visible) suggestion?.hide()
                chrome?.invoke(visible)
            }
        }
        mSliderController.onSeek = ::jumpToPage
        mSliderController.onTrackingChanged = { tracking ->
            trackingSlider = tracking
            if (tracking) {
                precheck?.cancel()
                precheck = null
                suggestion?.hide()
            }
            mReturn?.setTracking(tracking)
        }

        val size = galleryProvider.size()
        showSize(size)
        readPage = startPage
        mSliderController.currentIndex = startPage
        mSliderController.layoutMode = galleryView.layoutMode
        mInputHandler.layoutMode = galleryView.layoutMode

        ReaderSessionSetup.startReadingSession(
            mReadingSession, mLaunch.archive, mLaunch.tankSeed, startPage
        ) { mGalleryProvider?.size() ?: 0 }

        // Added before the window settings bind the page-area insets, so the
        // guide's thirds frame the same area as the real tap zones.
        val guide = if (GuideSettings.getGuideGallery()) {
            GalleryGuideView(this).also { (ViewUtils.requireView(this, R.id.main) as FrameLayout).addView(it) }
        } else {
            null
        }
        mChrome.applyInitialWindowSettings(guide)
    }

    private fun showGlFallbackView() {
        setContentView(R.layout.activity_gallery_fallback)
        val close = ViewUtils.requireView(this, R.id.gl_fallback_close)
        close.setOnClickListener { finish() }
        Log.w("GalleryActivity", "EGL init failed, switch to non-GL fallback page")
        Toast.makeText(this, R.string.gallery_gl_fallback_toast, Toast.LENGTH_LONG).show()
    }

    override fun onDestroy() {
        mInputHandler.shutdown()
        mSliderController.destroy()
        mPageHost.detach()
        movement.flush()
        // Drop pending posts (queued NotifyTasks + the 300ms onWindowFocusChanged
        // runnable) so none run against a destroyed Activity/window.
        mainHandler.removeCallbacksAndMessages(null)
        window.decorView.viewTreeObserver.removeOnGlobalLayoutListener(updateBackCallback)

        mGalleryProvider?.let { provider ->
            provider.setListener(null)
            provider.stop()
        }
        mGalleryProvider = null

        mChrome.clear()
        mContinuation = null
        mStampsCoordinator.clear()
        mChapters?.clear()
        mChapters = null
        mReturn = null

        super.onDestroy()
    }

    // Enabled only while back means something inside the reader (stamp
    // placement, the continuation panel); otherwise the system finishes the
    // reader with its predictive preview. The result is set in onCreate.
    private val backCallback = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = handleBack()
    }

    private val updateBackCallback = ViewTreeObserver.OnGlobalLayoutListener {
        backCallback.isEnabled = mStampsCoordinator.isPlacing || mContinuation?.isShowing == true
    }

    internal fun handleBack() {
        if (mStampsCoordinator.isPlacing) {
            mStampsCoordinator.exitPlacementMode()
        } else if (mContinuation?.isShowing == true) {
            mContinuation?.hide()
        } else {
            setResult(DownloadsScene.LOCAL_GALLERY_INFO_CHANGE, readerResult())
            BackDispatch.passThrough(onBackPressedDispatcher, backCallback)
        }
    }

    override fun onStart() {
        super.onStart()
        // Background downloads yield to the page on screen (audit PERF-13).
        ForegroundReading.enter()
    }

    override fun onStop() {
        super.onStop()
        ForegroundReading.exit()
        val currentPage = readPage.takeIf { it >= 0 } ?: mLaunch.page
        mReadingSession.stop(currentPage)
    }

    override fun onPause() {
        precheck?.cancel()
        precheck = null
        suggestion?.hide()
        super.onPause()
        val provider = mGalleryProvider
        mPageHost.saveScrollFraction(provider)
        // The local position is written at most once a second; write the latest
        // now, before the screen we return to reads it.
        provider?.flushLocalProgress()
        // Suspend auto page-turn while backgrounded; resumed in onResume().
        mInputHandler.pauseAutoRead()
        mPageHost.onPause()
        movement.flush()
    }

    override fun onResume() {
        super.onResume()
        // BaseActivity.onForegroundLockCheck may have launched MainActivity for
        // the security re-prompt — when CLEAR_TOP pops us, we end up
        // finishing. Don't touch GL resources on a doomed activity.
        if (isFinishing) return
        mPageHost.onResume()
        mInputHandler.resumeAutoRead()
    }


    /** Reopen the reader on the page it is showing once the lock is passed. */
    override fun lockResumeIntent(): Intent? = buildResumeIntent()

    private fun buildResumeIntent(): Intent? {
        val original = intent ?: return null
        // Before onCreate finished (redirected straight from onCreate) there
        // is no current page yet: keep the page a saved state holds (the
        // reader recreated after its process was killed), else the page the
        // original intent asked for. The slider's index says nothing then:
        // it starts at 0, which would reopen every such launch on the first
        // page. With a view it is the page on screen, or negative while
        // no page is laid out (still loading, or an error).
        val currentPage = if (mGalleryView != null) {
            readPage.takeIf { it >= 0 } ?: mLaunch.page
        } else {
            mSavedIndex.takeIf { it >= 0 } ?: original.getIntExtra(KEY_PAGE, -1)
        }
        return ReaderLaunch.resumeIntent(this, original, currentPage).also { resumed ->
            val saved = bookSettings?.directionSession?.save() ?: directionState
            if (saved != null) resumed.putExtra(ReadingDirections.STATE, saved)
            else if (resumed.hasExtra(ReadingDirections.TOKEN)) resumed.removeExtra(ReadingDirections.DEADLINE)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)

        mainHandler.postDelayed({
            if (hasFocus) applySystemUiState()
        }, 300)
    }

    private fun applySystemUiState() {
        mChrome.applySystemUiState(mSliderController.isShowSystemUi)
    }

    /**
     * Rotation, fold/unfold, multi-window resizes and keyboard attach arrive
     * here instead of recreating the reader (AndroidManifest configChanges,
     * audit PERF-02): a recreation ran provider.stop(), dropping the decoded
     * pages and every GL texture, and an online session redid its metadata
     * request. What follows the new size without help:
     * - GLRootView.onLayout relays its new bounds to GalleryView, whose
     *   layout managers refill the pages and recompute the tap areas; the
     *   GL surface is resized, not recreated, so the EGL context stays.
     * - GalleryHeader re-reads the moved display cutout from the insets.
     * - Image.initialize re-reads the display metrics for decode sampling
     *   (LRReaderApplication.onConfigurationChanged). Decoded pages are kept:
     *   the fit / fit-width / fit-height samples hold for both orientations
     *   (Image.readerSampleSize), so a rotation never shows them below 1x.
     * - A user-locked orientation is a requestedOrientation, so the system
     *   never rotates the window in the first place.
     * The reader layouts have no orientation-qualified resources; the menu
     * dialog's keyline padding (values-sw600dp) refreshes when it is reopened.
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        suggestion?.hide()
        super.onConfigurationChanged(newConfig)
        // The floating stamp card is anchored in screen pixels of the old layout.
        mStampsCoordinator.dismissCard()
        // Some devices re-show the system bars on rotation; restore the
        // immersive state the slider last asked for.
        applySystemUiState()
    }

    // ======== Input delegation ========

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (mInputRouter.onKeyDown(keyCode, event)) {
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (mInputHandler.handleKeyUp(keyCode)) {
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        mGalleryProvider?.onUserInteraction()
    }

    // ======== GalleryView.Listener (delegated to helpers) ========

    override fun onUpdateCurrentIndex(index: Int) {
        // A transient layout with no page on screen reports INVALID_INDEX (-1)
        // (e.g. right after a data change or an error view). Persisting it would
        // store a negative page locally and push progress=0 ("unread") to the
        // server, clobbering real (possibly cross-device) progress. Skip
        // persistence for it but still forward to the slider below so the UI
        // tracks the state change.
        val view = mGalleryView
        val persist = index >= 0 && view?.restoringPosition != true
        view?.restoredSourcePage?.takeIf { it >= 0 }?.let { readPage = it }
        if (persist) {
            readPage = index
            val provider = mGalleryProvider
            provider?.onPageRead(index)
            // Persist intra-page fraction in lockstep with page-index
            // changes — this is the same cadence the existing local SP
            // page progress uses, plus an onPause() backstop. Vertical
            // mode only: pager modes always report 0 and would just
            // overwrite a saved fraction with 0 every time the user
            // crossed a page boundary.
            mPageHost.saveScrollFraction(provider)
        }
        // Published by this render, before this call: the new index's pairing.
        postNotify(
            NOTIFY_KEY_CURRENT_INDEX, index, mGalleryView?.currentSpreadParity ?: GalleryView.PARITY_UNKNOWN,
            if (persist) RECORD_PROGRESS else 0,
        )
    }

    override fun onJumpLanded(first: Int, last: Int, token: Int) {
        postNotify(NOTIFY_KEY_JUMP_LANDED, first, last, token)
    }

    override fun onUpdateCurrentSpread(first: Int, last: Int) {
        postNotify(NOTIFY_KEY_CURRENT_SPREAD, first, last)
    }

    override fun onUpdateCurrentSplit(index: Int, half: Int) {
        postNotify(NOTIFY_KEY_CURRENT_SPLIT, index, half)
    }

    override fun onTapSliderArea() {
        postNotify(NOTIFY_KEY_TAP_SLIDER_AREA, if (mGalleryView?.stableMenuTap == true) 1 else 0)
    }

    override fun onTapMenuArea() {
        postNotify(NOTIFY_KEY_TAP_MENU_AREA, if (mGalleryView?.stableMenuTap == true) 1 else 0)
    }

    private fun toggleReaderMenu(stableTap: Boolean) {
        val opening = !mSliderController.isMenuShown
        mSliderController.toggleMenu()
        val opened = opening && mSliderController.isMenuShown
        if (!ReadingDirections.AVAILABLE || !stableTap || !opened) return
        val busy = mInputHandler.isAutoTransferring || mContinuation?.isShowing == true || mStampsCoordinator.isPlacing
        if (hasWindowFocus() && !busy && !com.lanraragi.reader.settings.AppLockGate.isLocked()) {
            val book = bookSettings ?: return
            val gallery = mGalleryView ?: return
            if (suggestion == null) suggestion = com.lanraragi.reader.ui.reader.DirectionSuggestion(findViewById(R.id.main))
            suggestion?.show(book, gallery, ::onTopBarSettingChanged)
        }
    }

    override fun onTapErrorText(index: Int) {
        postNotify(NOTIFY_KEY_TAP_ERROR_TEXT, index)
    }

    override fun onLongPressPage(index: Int, shown: PageShown?) {
        // Rare and carries the shown span, so a plain post instead of a pooled NotifyTask.
        mainHandler.post { mImageOps.showPageDialog(index, shown) }
    }

    override fun onPageTransformsChanged() {
        postNotify(NOTIFY_KEY_PAGE_TRANSFORMS, 0)
    }

    override fun onAutoTransferDone() {
        mInputHandler.onAutoTransferDone()
        // Fires on the GL render thread: on a forward page-turn attempt at
        // the last page (pager modes), on BOTTOM over-scroll at the end of
        // the strip (vertical mode) — but ALSO on TOP over-scroll at the
        // first page in vertical mode, which atLastPage filters out.
        // isReachEnd() reads render-thread layout state — same thread here,
        // so the read is safe. Unlike currentIndex (the first VISIBLE page),
        // it stays accurate in scroll mode when a tall page dominates the
        // viewport and the short last page is merely attached below it.
        val gv = mGalleryView ?: return
        val atEnd = gv.isReachEnd
        mainHandler.post {
            // A page turn past the last page: nowhere further to go here.
            if (atEnd) {
                Haptics.reject(window.decorView)
                if (mGalleryProvider?.size() == 1) movement.record(0, 0f, true)
                movement.flush()
            }
            val cursor = mLaunch.cursor
            if (cursor == null) mContinuation?.onEndOfBookEvent(atLastPage = atEnd)
            else if (atEnd) queueReader.end(cursor)
        }
    }

    /**
     * Launch the next archive picked by the continuation flow and finish this
     * reader so back returns to the originating list, not a reader stack.
     */
    @Suppress("TooGenericExceptionCaught")
    private fun launchNextArchive(next: Archive) {
        lifecycleScope.launch {
            try {
                val intent = GalleryOpenHelper.buildReadIntent(this@GalleryActivity, next)
                // singleTask (AndroidManifest): a live top instance would
                // swallow the intent via onNewIntent (not overridden). Mark
                // this instance finishing FIRST so the system creates a fresh
                // instance for the next archive. finish() must be immediately
                // followed by startActivity with no suspension in between —
                // the lifecycleScope coroutine would be cancelled once the
                // activity is destroyed.
                finish()
                startActivity(intent)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (BuildConfig.DEBUG) Log.e("GalleryActivity", "continuation launch failed", e)
                Toast.makeText(this@GalleryActivity, R.string.continuation_error, Toast.LENGTH_SHORT)
                    .show()
            }
        }
    }

    // ======== Reader stamps ========

    internal fun refreshStampsVisibility() {
        mStampsCoordinator.refreshVisibility()
    }

    internal fun areStampsAvailable(): Boolean = mStampsCoordinator.isAvailable()

    /** The page menu's "Show whole page" / "Split page", kept with the archive. */
    internal fun togglePageSplit(page: Int) {
        mGalleryView?.togglePageSplit(page)
    }

    /**
     * The page menu's "Rotate clockwise" / "counter-clockwise": [delta] degrees
     * from how the page shows now, kept with the archive. The stamp card of
     * the page closes: its markers move with the turn.
     */
    internal fun rotatePage(page: Int, delta: Int) {
        mStampsCoordinator.dismissCard()
        mGalleryView?.rotatePage(page, delta)
    }

    internal fun startStampPlacement() {
        mStampsCoordinator.startPlacement()
    }

    /**
     * A jump the user asked for (chapter list, page slider, stamp list): it
     * offers the way back until the next page turn, see ReaderReturnController.
     */
    internal fun jumpToPage(page0: Int) {
        val token = mReturn?.onJump(
            mSliderController.currentIndex, mSliderController.lastShownIndex,
            mPageHost.currentScrollPosition(), page0,
        )
        val view = mGalleryView ?: return
        if (token != null) view.jumpToPage(page0, token) else view.returnToPage(page0, 0f)
    }

    internal fun showStampedPagesDialog() {
        mStampsCoordinator.showStampedPagesDialog()
    }

    // ======== GalleryMenuHelper.SettingsCallback ========

    override fun onSettingsApplied(
        screenRotation: Int, layoutMode: Int, scaleMode: Int,
        startPosition: Int, keepScreenOn: Boolean,
        showClock: Boolean, showProgress: Boolean, showBattery: Boolean,
        showPageInterval: Boolean, volumePage: Boolean,
        reverseVolumePage: Boolean, readingFullscreen: Boolean,
        customScreenLightness: Boolean, screenLightness: Int,
        transferTime: Int
    ) {
        if (mGalleryView == null) return

        mChrome.applySettings(screenRotation, keepScreenOn, showClock, showProgress, showBattery)
        val layout = effective(ReaderLayout.defaults().copy(direction = layoutMode, scale = scaleMode, start = startPosition))
        mPageHost.applySettings(mGalleryProvider, layout, showPageInterval)

        mChrome.setScreenLightness(customScreenLightness, screenLightness)

        mSliderController.layoutMode = layout.direction
        mInputHandler.layoutMode = layout.direction

        refreshStampsVisibility()
    }

    override fun onGlobalDirectionChanged() {
        if (bookSettings == null) {
            transientDirection = null
            directionState = null
            intent.removeExtra(ReadingDirections.STATE)
        }
    }

    override fun onReadingFullscreenChanged() {
        // The fullscreen window flags and ImmersiveSystemUi are set up in
        // onCreate only. An explicit recreate() is not suppressed by the
        // manifest configChanges, which cover system config changes alone.
        recreate()
    }

    // ======== ReaderTopBar.Callback ========

    override fun onTopBarBack() = onBackPressedDispatcher.onBackPressed()

    override fun onTopBarSettings() {
        mSliderController.hideMenu()
        showSettingsDialog()
    }

    override fun direction() = effective().direction

    override fun canFollow() = ReadingDirections.AVAILABLE && bookSettings != null
    override fun followDirection() { bookSettings?.follow(::onTopBarSettingChanged) }

    override fun chooseDirection(value: Int) {
        val book = bookSettings
        if (book == null) {
            transientDirection = value
            directionState = ReadingDirections.transientState(intent, value)
        } else book.save(mapOf(ReadingSettings.KEY_READING_DIRECTION to value))
    }

    override fun onTopBarSettingChanged() = GalleryMenuHelper.applyStoredSettings(this)

    override fun onTopBarShiftPairing() = mPageHost.shiftPairing()

    override fun onTopBarPopup(open: Boolean) {
        if (open) suggestion?.hide()
        if (open) mSliderController.holdAutoHide() else mSliderController.resumeAutoHide()
    }

    private fun showSettingsDialog() {
        val book = bookSettings
        if (book == null) showGlobalSettings()
        else book.show(::onTopBarSettingChanged, ::showGlobalSettings, mImageOps::applyImmersiveToDialog)
    }

    private fun showGlobalSettings() {
        mChrome.showSettingsDialog(this, mImageOps::applyImmersiveToDialog)
    }

    // ======== NotifyTask (UI-thread dispatch) ========

    /** Runs [key] with [value] on the UI thread through a pooled [NotifyTask]. */
    private fun postNotify(key: Int, value: Int, value2: Int = 0, value3: Int = 0) {
        val task = mNotifyTaskPool.acquire() ?: NotifyTask()
        task.setData(key, value, value2, value3)
        mainHandler.post(task)
    }

    private inner class NotifyTask : Runnable {

        private var mKey = 0
        private var mValue = 0
        private var mValue2 = 0
        private var mValue3 = 0

        fun setData(key: Int, value: Int, value2: Int, value3: Int) {
            mKey = key
            mValue = value
            mValue2 = value2
            mValue3 = value3
        }

        override fun run() {
            when (mKey) {
                NOTIFY_KEY_SIZE -> showSize(mValue)
                NOTIFY_KEY_CURRENT_INDEX -> {
                    mSliderController.currentIndex = mValue
                    // A page turn invalidates the floating stamp card's anchor,
                    // so drop it here (fires per index change, not per animation
                    // frame). Accepted residual: zoom/pan on the SAME page keeps
                    // the card without tracking the marker — it self-heals on
                    // outside tap.
                    mStampsCoordinator.dismissCard()
                    // Reaching the last page silently warms the next-archive
                    // resolution so the continuation panel (or the
                    // swipe-through jump) is instant on the first forward
                    // attempt instead of showing a loading state.
                    mContinuation?.onPageShown(mValue, mGalleryProvider?.size() ?: 0)
                    if (mValue3 == RECORD_PROGRESS) mTankProgress?.onPageShown(mValue)
                    mPageHost.onSpreadShown(mValue2)
                    mReturn?.onPageShown(mValue, mSliderController.lastShownIndex, mGalleryProvider?.size() ?: 0)
                }
                NOTIFY_KEY_CURRENT_SPREAD -> {
                    mSliderController.setShownPages(mValue, mValue2)
                    // The last spread reports its first page as the index.
                    mContinuation?.onPageShown(mValue2, mGalleryProvider?.size() ?: 0)
                    mReturn?.onPageShown(mValue, mValue2, mGalleryProvider?.size() ?: 0)
                }
                NOTIFY_KEY_CURRENT_SPLIT -> {
                    mSliderController.setShownHalf(mValue, mValue2)
                    // The other half moves a stamp card's anchor off screen.
                    mStampsCoordinator.dismissCard()
                }
                NOTIFY_KEY_JUMP_LANDED -> mReturn?.onJumpLanded(mValue, mValue2, mValue3, mGalleryProvider?.size() ?: 0)
                // GalleryView still splits the centre column into a menu and
                // a slider area; both halves (and the menu keys) toggle the
                // one menu. The settings dialog opens from the top bar.
                NOTIFY_KEY_TAP_MENU_AREA, NOTIFY_KEY_TAP_SLIDER_AREA -> toggleReaderMenu(mValue == 1)
                NOTIFY_KEY_TAP_ERROR_TEXT -> mGalleryProvider?.forceRequest(mValue)
                NOTIFY_KEY_PAGE_TRANSFORMS -> mStampsCoordinator.onPageTransformsChanged()
            }
            // Auto page-turn keeps turning under the open chapter list.
            mChapters?.onReaderChanged()
            mNotifyTaskPool.release(this)
        }
    }
}
