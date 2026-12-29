package com.lanraragi.reader.ui.scene.gallery.detail

import com.lanraragi.reader.archive.ArchiveDetailLoader
import com.lanraragi.reader.archive.ArchiveRatingWriter
import com.lanraragi.reader.domain.Tankoubon
import com.lanraragi.reader.tankoubon.TankRepository
import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.BuildConfig
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.toDegradedArchiveDetail
import com.lanraragi.reader.event.AppEventBus
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.server.TankoubonSupportGate
import com.lanraragi.reader.server.OrphanProfileException
import com.lanraragi.reader.server.probeSourceHealthy
import com.lanraragi.reader.server.resolveSourceBaseUrl
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.domain.ArchiveDetail
import com.lanraragi.reader.download.DownloadManager
import com.lanraragi.reader.reading.LocalReadingProgress
import com.lanraragi.reader.reading.ReaderPageCache
import com.lanraragi.reader.reading.ReadingProgressReconciler
import com.lanraragi.reader.reading.ReadingProgressTracker
import com.lanraragi.reader.ui.TankMembershipSyncFactory
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.domain.FavoriteState

/**
 * ViewModel for [GalleryDetailScene]. Manages gallery detail state, gallery info,
 * loading state, and favorite status.
 *
 * The Scene observes [StateFlow] properties and updates the UI accordingly.
 * View references, dialog display, helpers, and navigation remain in the Scene.
 */
class GalleryDetailViewModel(
    private val data: () -> IDataModule = { ServiceRegistry.dataModule },
    private val client: () -> OkHttpClient = { ServiceRegistry.networkModule.okHttpClient },
    private val appContext: () -> Context = { ServiceRegistry.appModule.getContext() },
    /** Writes ratings to the server; the app's process-wide instance. */
    private val ratingWriter: ArchiveRatingWriter = ArchiveRatingWriter.default,
) : ViewModel() {

    // -------------------------------------------------------------------------
    // State constants
    // -------------------------------------------------------------------------

    companion object {
        private const val TAG = "GalleryDetailVM"
        private const val HTTP_BAD_REQUEST = 400
        private const val HTTP_NOT_FOUND = 404

        /**
         * Key of the process-wide detail and favorite caches. An arcid is a
         * content hash, so the same file on two servers shares it; keying by
         * arcid alone replayed one server's detail on the other's page (#94).
         */
        internal fun detailCacheKey(profileId: Long, arcid: String) = "$profileId/$arcid"
    }

    // -------------------------------------------------------------------------
    // Navigation arguments (set once from Bundle)
    // -------------------------------------------------------------------------

    private val _action = MutableStateFlow<String?>(null)

    /** The action that opened this scene (currently only ACTION_ARCHIVE). */
    val action: StateFlow<String?> = _action.asStateFlow()

    private val _arcid = MutableStateFlow<String?>(null)

    /** Gallery arcid populated by the action handler. */
    val arcid: StateFlow<String?> = _arcid.asStateFlow()

    // -------------------------------------------------------------------------
    // Gallery data
    // -------------------------------------------------------------------------

    private val _archive = MutableStateFlow<Archive?>(null)

    /**
     * Archive (domain model) of the navigation argument. Populated by
     * [setArchive] from `GalleryDetailScene.handleArgs`. Until the
     * detail-API response lands this is the only source for the eager
     * header bind (thumb / title); after that, [archiveDetail] is the
     * canonical truth source via [getEffectiveArchive].
     */
    val archive: StateFlow<Archive?> = _archive.asStateFlow()

    private val _archiveDetail = MutableStateFlow<ArchiveDetail?>(null)

    /** Canonical detail-page domain model. Populated by [requestGalleryDetail] or [tryLoadFromCache]. */
    val archiveDetail: StateFlow<ArchiveDetail?> = _archiveDetail.asStateFlow()

    private val _favoriteState = MutableStateFlow<FavoriteState?>(null)

    /**
     * Whether the current archive is favorited and, if so, under which slot
     * label. `null` means "favorite status not yet resolved" (e.g. detail
     * still loading or cache hit before the categories API call returns).
     */
    val favoriteState: StateFlow<FavoriteState?> = _favoriteState.asStateFlow()

    private val _currentRating = MutableStateFlow<Float?>(null)

    /**
     * The rating currently shown / submitted by the user this session. `null`
     * means "not yet known" (detail still loading). Archive is an immutable
     * `val` so the user's edits live here rather than via in-place mutation.
     *
     * onBackPressed compares this against the initial rating to decide
     * whether to fire a result Bundle.
     */
    val currentRating: StateFlow<Float?> = _currentRating.asStateFlow()

    private val _archiveTankoubons = MutableStateFlow<List<Tankoubon>?>(null)

    /**
     * Tankoubons on the source server that contain this archive. `null` =
     * unknown (not loaded yet, pre-0.9.8 server, lookup failure) and hides
     * the section; an EMPTY list means the server answered and the archive
     * is in no tank, which still shows the section so its Edit entry can
     * add the archive to one (spec 2026-09-22 §6).
     */
    val archiveTankoubons: StateFlow<List<Tankoubon>?> = _archiveTankoubons.asStateFlow()

    init {
        // A tank deleted elsewhere (its pages opened from this row, a list
        // batch) leaves the row at once; a reload would only find it gone (#105).
        viewModelScope.launch {
            AppEventBus.archiveDeletedEvent.collect { event ->
                _archiveTankoubons.update { tanks -> tanks?.filterNot { it.id == event.arcid } }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Loading state
    // -------------------------------------------------------------------------

    private val _state = MutableStateFlow<DetailState>(DetailState.Init)

    /** What the page shows; every transition happens in this class. */
    val state: StateFlow<DetailState> = _state.asStateFlow()

    /**
     * Opens the page once per ViewModel: a re-created view (rotation, the
     * scene re-attached) keeps the state and any request in flight. Shows
     * the detail at once when it is in memory or cached, else requests it.
     */
    fun open(categoryInfoSuffix: String, categoryCountSuffix: String) {
        if (_state.value != DetailState.Init) return
        when {
            !tryLoadFromCache() -> _state.value = DetailState.Failed(null)
            _archiveDetail.value != null -> _state.value = DetailState.Shown()
            !requestGalleryDetail(categoryInfoSuffix, categoryCountSuffix) -> _state.value = DetailState.Failed(null)
        }
    }

    /** Fetches the detail again unless a fetch already runs (refresh menu, banner retry, error tip). */
    fun refresh(categoryInfoSuffix: String, categoryCountSuffix: String) {
        if (_state.value.isLoading) return
        requestGalleryDetail(categoryInfoSuffix, categoryCountSuffix)
    }

    // -------------------------------------------------------------------------
    // Setters
    // -------------------------------------------------------------------------

    fun setAction(action: String?) {
        _action.value = action
    }

    fun setArcid(arcid: String?) {
        _arcid.value = arcid
    }

    fun setArchive(archive: Archive?) {
        _archive.value = archive
    }

    /**
     * Set the canonical [ArchiveDetail] truth source. Called from the
     * Scene's `onRestore` when reviving a saved-state Bundle (process
     * death recovery).
     */
    fun setArchiveDetail(detail: ArchiveDetail?) {
        _archiveDetail.value = detail
        _currentRating.value = detail?.archive?.rating
    }

    /**
     * Update the in-memory favorite indicator. Called from the LRR
     * categories lookup (in [requestGalleryDetail]) and from the heart-icon
     * dialog after a successful add/remove operation. Mirrors the new
     * value into [favoriteStateCache] so a follow-up cache-hit navigation
     * sees the updated favorite immediately.
     */
    fun updateFavoriteState(state: FavoriteState?) {
        _favoriteState.value = state
        val arcid = getEffectiveArcid()
        if (arcid != null && state != null) {
            favoriteStateCache.put(cacheKey(arcid), state)
        }
    }

    /**
     * Submit a new rating to LANraragi with **optimistic UI**: the
     * ViewModel-visible state ([_currentRating], [_archiveDetail]),
     * the in-memory LRU detail cache, and the local DownloadInfo row are
     * **all** updated synchronously before the network PUT runs. If the
     * server rejects the change the writes are rolled back and an event
     * is emitted on [ratingError] for the Scene to toast and restore the
     * RatingBar position.
     *
     * Pass `rating = 0f` to clear the rating tag entirely (LRR
     * convention: no `rating:` tag = unrated).
     *
     * Successive calls cancel the previous in-flight PUT so the user can
     * keep adjusting the bar without queueing up stale writes.
     */
    fun submitRating(rating: Float) {
        val arcid = getEffectiveArcid() ?: return
        val previousRating = _currentRating.value
        val previousAd = _archiveDetail.value
        val key = cacheKey(arcid)

        // No-op if the user lifts their finger on the same value the
        // server already has; saves a round-trip and prevents needless
        // RatingBar bouncing.
        if (previousRating != null && previousRating == rating) return

        // === Optimistic write: every SSOT immediately reflects the new
        //     rating so any subsequent navigation / cache hit observes
        //     the change before the PUT lands. ===
        _currentRating.value = rating
        if (previousAd != null && previousAd.archive.arcid == arcid) {
            val updatedAd = previousAd.copy(
                archive = previousAd.archive.copy(rating = rating)
            )
            _archiveDetail.value = updatedAd
            data().archiveDetailCache.put(key, updatedAd)
        }

        // The write runs in ArchiveRatingWriter's process scope, keyed by
        // arcid: leaving this entry never cancels it (the optimistic cache
        // write above is already visible), and only a newer rating of the
        // SAME archive supersedes a pending PUT.
        ratingWriter.submit(getSourceProfileId(), arcid, rating) { e ->
            withContext(Dispatchers.Main) {
                // Roll back every SSOT we touched: the shared cache
                // always, this screen's state only if it still shows
                // the same archive.
                if (previousAd != null) {
                    data().archiveDetailCache.put(key, previousAd)
                }
                if (getEffectiveArcid() == arcid) {
                    _currentRating.value = previousRating
                    if (previousAd != null) _archiveDetail.value = previousAd
                    _ratingError.trySend(e)
                }
            }
        }
    }

    // -------------------------------------------------------------------------
    // Derived accessors
    // -------------------------------------------------------------------------

    /**
     * Returns the effective arcid, preferring archiveDetail > archive >
     * arcid argument.
     */
    fun getEffectiveArcid(): String? {
        return _archiveDetail.value?.archive?.arcid
            ?: _archive.value?.arcid
            ?: _arcid.value
    }

    /**
     * Returns the best available [Archive] for display. Prefers the rich
     * detail when loaded (now sourced directly from `_archiveDetail`),
     * otherwise the navigation argument [_archive].
     */
    fun getEffectiveArchive(): Archive? {
        return _archiveDetail.value?.archive ?: _archive.value
    }

    /**
     * The archive's true source profile id, sourced from the navigation
     * argument (which the Scene populates from Room's
     * ARCHIVE_LOCAL_STATE — the canonical persistent record). We
     * deliberately avoid [getEffectiveArchive] here because that
     * accessor prefers `_archiveDetail`, which can be hydrated from
     * the in-memory LRU detail cache. A 1.12.7-era cache entry would
     * carry a stale `serverProfileId = active profile` (regression
     * fixed in 1.12.8), so falling through to detail's snapshot would
     * keep routing the user back to the wrong server even after the
     * underlying mapper bug was fixed.
     */
    fun getSourceProfileId(): Long = _archive.value?.serverProfileId ?: 0L

    /**
     * The 1-indexed page the header's "X/Y P" shows: the page the reader
     * opens on, by the same reconcile of the local save and the server
     * snapshot ([ReadingProgressReconciler.resolveOffline]) that picks the
     * reader's start page. Showing either side alone disagreed with the
     * reader: the raw server value after a local read that outran it, or
     * the raw local page after a newer read on another device.
     * Null before any archive is known.
     */
    fun displayedReadPage1(): Int? {
        val archive = getEffectiveArchive() ?: return null
        return ReadingProgressReconciler.resolveOffline(
            appContext(),
            archive.arcid, archive.progress, archive.lastreadtime, getSourceProfileId(),
        ) + 1
    }

    private fun cacheKey(arcid: String) = detailCacheKey(getSourceProfileId(), arcid)

    /**
     * Resolve the LANraragi base URL that owns this archive. Routes by
     * the archive's `serverProfileId` so a download originally fetched
     * from server B is contacted at server B even when the user has
     * since switched the active profile to server A.
     *
     * @throws OrphanProfileException when the source profile no longer
     *         exists (deleted) and there is no active-profile fallback.
     */
    private suspend fun resolveSourceServerUrl(): String {
        return resolveSourceBaseUrl(getSourceProfileId(), data().profileLookupCache)
    }

    /** The reverse lookup (it never calls [TankRepository.loadAll]). */
    private val tanks by lazy { TankRepository(TankMembershipSyncFactory.runnerSafely()::sync) }

    /**
     * Reverse-lookup the tankoubons containing this archive, source-profile
     * routed. Silent by design: UNSUPPORTED/404/any failure leaves the list
     * empty so the detail row simply hides — pre-0.9.8 servers must not
     * error-spam the detail page.
     */
    fun loadArchiveTankoubons() {
        val arcid = getEffectiveArcid() ?: return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val conn = ServerConnections.forProfile(getSourceProfileId())
                if (TankoubonSupportGate.isUnsupported(conn.baseUrl)) return@launch
                _archiveTankoubons.value = tanks.tanksContaining(conn, arcid)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                suspendRunCatching { resolveSourceServerUrl() }.getOrNull()
                    ?.let { TankoubonSupportGate.markFrom(it, e) }
                _archiveTankoubons.value = null
            }
        }
    }

    // -------------------------------------------------------------------------
    // Local reading progress (reactive)
    //
    // Tracks the latest 0-indexed page persisted by the reader for the current
    // gallery's arcid. Re-emits whenever the reader writes to local storage,
    // so the detail UI sees fresh progress as soon as the user returns from
    // the reader instead of relying on a one-shot onResume re-read.
    // -------------------------------------------------------------------------

    @OptIn(ExperimentalCoroutinesApi::class)
    val localReadingPage: StateFlow<Int> = combine(
        _archiveDetail, _archive, _arcid
    ) { ad, archive, argArcid ->
        // Source profile from the nav arg, as in [getSourceProfileId]: the
        // reader saves under it, so a download of another server must show
        // its page here too (audit 2026-10-06c C37 note).
        (ad?.archive?.arcid ?: archive?.arcid ?: argArcid) to (archive?.serverProfileId ?: 0L)
    }
        .distinctUntilChanged()
        .flatMapLatest { (arcid, serverProfileId) ->
            if (arcid.isNullOrEmpty()) {
                flowOf(ReadingProgressTracker.NO_LOCAL_PROGRESS)
            } else {
                ReadingProgressTracker.progressFlow(LocalReadingProgress.sourceProfile(serverProfileId), arcid)
            }
        }
        // Lazily started so the flow does not run (and does not touch
        // ServiceRegistry / SharedPreferences) until the Scene subscribes.
        // Avoids needless work on VM construction and keeps
        // unit tests (which never collect) free of Android dependencies.
        .stateIn(viewModelScope, SharingStarted.Lazily, ReadingProgressTracker.NO_LOCAL_PROGRESS)

    // -------------------------------------------------------------------------
    // Detail-page reading preload
    // -------------------------------------------------------------------------

    /**
     * Background job that preloads reading pages from the detail page. It
     * owns the app-scope warm it awaits ([ReaderPageCache.joinOwned]), so
     * cancelling it stops the server extraction, downloads and decode too.
     */
    @Volatile
    private var detailPreloadJob: Job? = null

    /**
     * Set when the page is left, cleared by the next [requestGalleryDetail]:
     * a fetch still in flight when the user left must not start a preload.
     */
    @Volatile
    private var readingPreloadSuppressed = false

    /** The user left the detail page: stop its reading preload (audit C18). */
    fun cancelReadingPreload() {
        readingPreloadSuppressed = true
        detailPreloadJob?.cancel()
        detailPreloadJob = null
    }

    /**
     * Warm up the reader before the user taps "open". For downloaded
     * archives we list the local directory and decode the start page
     * straight into the [ReaderPageCache] decoded slot. For LRR-only
     * archives we fall back to [ReaderPageCache.preloadForDetail],
     * which downloads bytes and decode-warms the same slot.
     *
     * Either way, [DirGalleryProvider]/[com.lanraragi.reader.reading.LRRGalleryProvider]
     * gets a chance to skip the first-page decode on next reader open.
     *
     * [archive] is the freshly fetched detail's archive, passed in: the
     * trigger used to read the load event's replay cache, which was always
     * empty (replay 0 then), so the preload never ran (audit C18 ruling R9).
     */
    private fun triggerReadingPreload(arcId: String, archive: Archive) {
        detailPreloadJob?.cancel()
        if (readingPreloadSuppressed) return
        val context = appContext()

        // Same offline-reconcile math as GalleryOpenHelper and the Dir seed
        // (the old timestamp-blind maxOf heuristic could warm a page the
        // reader's reconciler would never resolve to). `archive` here is the
        // freshly-fetched detail metadata, so this also matches the restore
        // flow's own fresh reconcile — the provider's post-resolve consume
        // picks the slot up even when SP and snapshot disagree.
        val startPage = ReadingProgressReconciler.resolveOffline(
            context, arcId, archive.progress, archive.lastreadtime, archive.serverProfileId
        )

        detailPreloadJob = viewModelScope.launch {
            val book = ReaderPageCache.WarmBook(archive) { warm, paths ->
                launch(Dispatchers.IO) {
                    suspendRunCatching { data().readingDirections?.detail(warm, paths, startPage) }
                        .onFailure { android.util.Log.w(TAG, "Direction probe unavailable") }
                }
            }
            // Resolve the local download directory (DB lookup) off the
            // main thread before deciding which warmup path to use.
            val dir = withContext(Dispatchers.IO) {
                com.lanraragi.reader.ui.GalleryOpenHelper
                    .getLocalDownloadDir(context, archive)
            }
            if (dir != null) {
                if (BuildConfig.DEBUG) {
                    android.util.Log.i(
                        TAG,
                        "[WARM] detailVM DIR trigger arcid=$arcId page=$startPage"
                    )
                }
                val storage = com.lanraragi.reader.storage.StorageFile(dir)
                ReaderPageCache.joinOwned(
                    ReaderPageCache.warmDir(context, arcId, storage, startPage, archive.serverProfileId, book)
                )
                return@launch
            }
            val serverUrl = try {
                resolveSourceServerUrl()
            } catch (_: OrphanProfileException) {
                // Source profile is gone — preloading from network is
                // impossible. The reader will surface a localised tip
                // when the user actually opens the gallery.
                return@launch
            }
            if (BuildConfig.DEBUG) {
                android.util.Log.i(
                    TAG,
                    "[WARM] detailVM LRR trigger arcid=$arcId page=$startPage"
                )
            }
            ReaderPageCache.joinOwned(
                ReaderPageCache.preloadForDetail(context, arcId, serverUrl, startPage, archive.serverProfileId, book)
            )
        }
    }

    // Buffered channel: an event sent while the view is stopped or gone
    // waits for the next collector (see ServerListViewModel._uiEvent).
    private val _ratingError = Channel<Exception>(Channel.BUFFERED)

    /**
     * Emitted when an in-flight rating PUT fails after the optimistic UI
     * write. The Scene listens to roll back the visible rating and toast
     * the user.
     */
    val ratingError: Flow<Exception> = _ratingError.receiveAsFlow()

    /** Cancels the previous detail fetch when refresh is invoked twice in a row. */
    private var requestJob: Job? = null

    /**
     * Per-archive favorite-state cache (process-wide, next to `archiveDetailCache`,
 * cleared with it) so that cache-hit detail navigations
     * (LRU `archiveDetailCache` already remembered the metadata) restore
     * the heart icon instead of momentarily showing "no category" until
     * the next categories request lands.
     */
    private val favoriteStateCache get() = data().archiveFavoriteCache

    // -------------------------------------------------------------------------
    // Download state tracking
    // -------------------------------------------------------------------------

    private val _downloadState = MutableStateFlow(DownloadState.INVALID)

    /** Current download state for the displayed gallery. */
    val downloadState: StateFlow<DownloadState> = _downloadState.asStateFlow()

    private var downloadStateJob: Job? = null

    /**
     * Shows [arcid]'s download state, re-read whenever Room records a change
     * to any download's state. The in-memory state is the one read: it is
     * written first (Room follows through the write queue), so a lagging or
     * failed Room write cannot show an older state.
     */
    fun initDownloadState(arcid: String?) {
        downloadStateJob?.cancel()
        if (arcid.isNullOrEmpty()) {
            _downloadState.value = DownloadState.INVALID
            return
        }
        _downloadState.value = downloadManager.getDownloadState(arcid)
        downloadStateJob = viewModelScope.launch {
            downloadManager.observeDownloadStates()
                .collect { _downloadState.value = downloadManager.getDownloadState(arcid) }
        }
    }

    /**
     * Re-query the current download state from [DownloadManager].
     */
    fun refreshDownloadState() {
        val arcid = getEffectiveArcid()
        if (arcid.isNullOrEmpty()) return
        _downloadState.value = downloadManager.getDownloadState(arcid)
    }

    // -------------------------------------------------------------------------
    // Service accessors, so the Scene does not need to import ServiceRegistry
    // -------------------------------------------------------------------------

    /** The app's [DownloadManager] singleton. */
    val downloadManager: DownloadManager
        get() = data().downloadManager

    // -------------------------------------------------------------------------
    // Data operations (all dispatched on viewModelScope so they outlive the Scene)
    // -------------------------------------------------------------------------

    /**
     * Copies the freshly fetched [archive] into its download row, if the
     * download still exists. Main thread: the live row is mutated there and
     * persisted through the download write queue, so it cannot be written
     * mid-transition or after a queued delete (audit 2026-10-06b STAB-01).
     */
    fun updateDownloadRowFromDetail(archive: Archive) {
        downloadManager.updateDownloadInfo(archive.arcid) { it.updateInfo(archive) }
    }

    /**
     * Suspends to check whether [arcid] is in the local favorites table.
     * Runs on [Dispatchers.IO].
     */
    suspend fun isLocalFavorite(arcid: String?): Boolean = withContext(Dispatchers.IO) {
        if (arcid != null) {
            data().favoritesRepository.containsLocalFavorite(arcid, getSourceProfileId())
        } else {
            false
        }
    }

    // -------------------------------------------------------------------------
    // Detail request (LRR metadata fetch + category favorite detection)
    // -------------------------------------------------------------------------

    /**
     * Fetches archive metadata from LANraragi and queries categories for
     * favorite status. On success, updates [_archiveDetail],
     * [_currentRating] and [_favoriteState], then [state] turns
     * [DetailState.Shown]. On failure, see [emitDetailFailure]. While it
     * runs, [state] is [DetailState.LoadingBelowHeader] when the navigation
     * archive can stand in for the header, else [DetailState.Loading].
     *
     * Subsequent calls cancel the in-flight job — the user should always
     * see "last-write-wins" behaviour even when tapping refresh
     * repeatedly. Without this, multiple parallel coroutines would race
     * to write `_favoriteState` and the user can lose their categories
     * to a stale response.
     *
     * @param categoryInfoSuffix localized string for " etc." suffix
     * @param categoryCountSuffix localized string for " categories" suffix
     * @return true if the request was dispatched, false if prerequisites are missing
     */
    fun requestGalleryDetail(
        categoryInfoSuffix: String,
        categoryCountSuffix: String
    ): Boolean {
        val arcid = getEffectiveArcid()
        if (arcid.isNullOrEmpty()) {
            return false
        }
        readingPreloadSuppressed = false

        // Cancel any previous in-flight fetch so its late response cannot
        // overwrite the freshly issued one's result.
        requestJob?.cancel()
        _state.value = if (_archive.value != null && _archiveDetail.value == null) {
            DetailState.LoadingBelowHeader
        } else {
            DetailState.Loading
        }
        requestJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                // Resolve inside the coroutine: ProfileLookupCache may be
                // cold on first launch and resolveSourceBaseUrl suspends
                // until it hydrates. OrphanProfileException is surfaced
                // through detailError just like any other fetch failure.
                //
                // Read the source id from `_archive` (Room nav arg), not
                // from `getEffectiveArchive` — the latter would echo a
                // 1.12.7-era polluted LRU entry back into the freshly
                // built ArchiveDetail, perpetuating the wrong sid.
                val conn = ServerConnections.forProfile(getSourceProfileId())
                val ad = ArchiveDetailLoader.detail(conn, arcid)

                // Query the categories holding this archive (per-archive
                // endpoint, not the full list) for the favourite heart.
                // Failure here is non-fatal — keep the previously known
                // favorite state rather than blanking it.
                try {
                    val categories = ArchiveDetailLoader.categories(conn, arcid)
                    val matchedNames = mutableListOf<String>()
                    for (cat in categories) {
                        if (!cat.isDynamic() && cat.archives.contains(arcid)) {
                            cat.name?.let { matchedNames.add(it) }
                        }
                    }
                    val newState = if (matchedNames.isNotEmpty()) {
                        val displayName = if (matchedNames.size == 1) {
                            matchedNames[0]
                        } else {
                            matchedNames[0] +
                                categoryInfoSuffix +
                                matchedNames.size +
                                categoryCountSuffix
                        }
                        FavoriteState(isFavorited = true, name = displayName)
                    } else {
                        FavoriteState(isFavorited = false, name = null)
                    }
                    favoriteStateCache.put(cacheKey(arcid), newState)
                    _favoriteState.value = newState
                } catch (catEx: Exception) {
                    if (catEx is kotlinx.coroutines.CancellationException) throw catEx
                    android.util.Log.w(
                        TAG,
                        "Failed to query categories for favorite status",
                        catEx
                    )
                    // Keep the prior favorite state — better to show stale
                    // than to blink to "not favorited".
                }

                // Cache the detail
                data().archiveDetailCache.put(cacheKey(arcid), ad)

                _archiveDetail.value = ad
                _currentRating.value = ad.archive.rating
                rowSyncPending = true
                // After the detail write, so the shown page reads the fresh content.
                _state.value = DetailState.Shown(load = ++loads)

                loadArchiveTankoubons()

                // Preload reading pages in background
                triggerReadingPreload(arcid, ad.archive)
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                android.util.Log.e(TAG, "LRR metadata fetch failed", e)
                emitDetailFailure(disambiguateSourceFailure(e))
            }
        }
        return true
    }

    /**
     * Re-classify a 4xx-flavoured fetch failure based on whether the
     * source server itself is alive. Reverse proxies in front of an
     * offline LANraragi backend often respond 400/404/502 on every
     * request — without a probe we cannot distinguish that from a
     * genuinely missing archive, so the banner can falsely promise
     * `已删除` when the user only stopped the server.
     *
     * The probe runs only on those status codes so the happy path is
     * unaffected; on any other exception type (including the
     * connect/timeout cases) we return the original unchanged.
     */
    private suspend fun disambiguateSourceFailure(e: Exception): Exception {
        if (e !is LRRHttpException) return e
        if (e.code != HTTP_BAD_REQUEST && e.code != HTTP_NOT_FOUND) return e
        val baseUrl = suspendRunCatching { resolveSourceServerUrl() }
            .getOrElse { return e }
        val healthy = probeSourceHealthy(client(), baseUrl)
        return if (healthy) {
            // Server answered /api/info → the original 4xx really was
            // about this archive; keep the original exception so the
            // classifier maps it to the `已删除 / not found` banner.
            e
        } else {
            // Probe also failed → the upstream is offline (or a proxy
            // is misbehaving). Surface as a connection failure so the
            // banner reads `不可达`, matching the genuine-down case.
            java.net.ConnectException("Source server health probe failed").also {
                it.initCause(e)
            }
        }
    }

    /**
     * Route a detail-fetch failure to either the banner flow (cache-
     * first: the page already has displayable data, banner stays atop
     * content) or the full-screen flow (no usable data → big sad
     * pandroid). Falls back to seeding [_archiveDetail] from the
     * navigation [_archive] when nothing else is on hand: the local
     * Archive entity carries enough fields (title / thumb / tags) to
     * paint a useful page even if the source server is unreachable.
     */
    private fun emitDetailFailure(e: Exception) {
        if (_archiveDetail.value == null) {
            val arg = _archive.value
            if (arg != null) {
                _archiveDetail.value = arg.toDegradedArchiveDetail()
                if (_currentRating.value == null) {
                    _currentRating.value = arg.rating
                }
            }
        }
        _state.value = if (_archiveDetail.value != null) {
            DetailState.Shown(sourceError = e, load = loads)
        } else {
            DetailState.Failed(e)
        }
    }

    /** Fetches that succeeded; see [DetailState.Shown.load]. */
    @Volatile
    private var loads = 0

    /** A fetch succeeded and [syncDownloadRow] has not run for it yet. */
    @Volatile
    private var rowSyncPending = false

    /**
     * A fresh detail is shown: re-read the download state, and refresh the
     * download row's thumb when the server's changed. The same arcid on
     * another server is another server's row (#94). The download state
     * itself is the scheduler's and is not copied back (audit 2026-10-06b
     * STAB-01); the row goes through the ordered download write queue.
     * Main thread (the download rows are main-thread owned).
     *
     * @return the row's thumb was stale: load the cover from the network
     */
    fun syncDownloadRow(): Boolean {
        // Once per fetch that succeeded: never for a cache hit, the stand-in
        // detail of a failed fetch, or a re-created view.
        if (!rowSyncPending) return false
        rowSyncPending = false
        val ad = _archiveDetail.value ?: return false
        refreshDownloadState()
        if (downloadState.value == DownloadState.INVALID) return false
        val di = downloadManager.getDownloadInfo(ad.archive.arcid)
            ?.takeIf { it.serverProfileId == getSourceProfileId() }
        if (di == null || di.thumb == null || di.thumb == ad.archive.thumbnailUrl) return false
        updateDownloadRowFromDetail(ad.archive)
        return true
    }

    // -------------------------------------------------------------------------
    // Cache lookup
    // -------------------------------------------------------------------------

    /**
     * Attempts to load gallery detail from cache if not already present.
     * Returns true if data is available or a request should be made,
     * false if the gid is invalid.
     */
    fun tryLoadFromCache(): Boolean {
        if (_archiveDetail.value != null) return true

        val arcid = getEffectiveArcid() ?: return false

        val key = cacheKey(arcid)
        val cached = data().archiveDetailCache.get(key)
        if (cached != null) {
            _archiveDetail.value = cached
            _currentRating.value = cached.archive.rating
            // Restore the heart-icon state if we resolved it on a prior
            // visit; otherwise the binder briefly shows "not favorited"
            // until the next requestGalleryDetail finishes.
            favoriteStateCache[key]?.let { _favoriteState.value = it }
            // Cache hits skip requestGalleryDetail, so the tank row needs
            // its own kick here.
            loadArchiveTankoubons()
            return true
        }
        return true
    }

}
