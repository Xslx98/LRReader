package com.lanraragi.reader.ui.scene.gallery.list

import android.os.Parcelable
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.archive.ArchiveUploadService
import com.lanraragi.reader.archive.BatchOp
import com.lanraragi.reader.archive.ListBatchOps
import com.lanraragi.reader.archive.ListBatchWrites
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRTagCache
import com.lanraragi.reader.tankoubon.TankCategorySyncer
import com.lanraragi.reader.tankoubon.TankMemberOrderOps
import com.lanraragi.reader.tankoubon.TankMemberPlacement
import com.lanraragi.reader.tankoubon.TankTagSyncer
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.tankoubon.TankRepository
import com.lanraragi.reader.ui.TankMembershipSyncFactory
import com.lanraragi.reader.ui.list.SelectionModel
import com.lanraragi.reader.download.DownloadRequests
import com.lanraragi.reader.download.DownloadManager
import com.lanraragi.reader.client.api.friendlyError
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import com.lanraragi.reader.download.DownloadLoadState
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.parcelize.Parcelize

/**
 * ViewModel of one gallery list scene (scoped to the scene, so every list on the
 * back stack has its own). Batch writes run on [ListBatchWrites]'s process scope
 * and outlive it; an upload is bound to the scene's progress dialog.
 *
 * Also follows which archives are downloaded (from Room), so the Scene does
 * not observe the download manager itself. The Scene observes [downloadEvent] to
 * update adapter items. (Favourite changes are deliberately not observed:
 * list rows render no favourite state.)
 */
class GalleryListViewModel(
    private val saved: SavedStateHandle = SavedStateHandle(),
) : ViewModel() {

    // -------------------------------------------------------------------------
    // Search chrome
    // -------------------------------------------------------------------------

    /**
     * What the search chrome shows (see [SearchChrome]); saved with the
     * screen, so a rotation or a process-death restore comes back to it.
     */
    val searchChrome: StateFlow<SearchChrome> = saved.getStateFlow(KEY_SEARCH_CHROME, SearchChrome.Normal)

    /** Moves the search chrome to [chrome]; the scene renders the change. */
    fun setSearchChrome(chrome: SearchChrome) {
        saved[KEY_SEARCH_CHROME] = chrome
    }

    /** The list's multi-select, by arcid; saved with the screen like [searchChrome]. */
    val selection = SelectionModel(saved)

    /** The multi-tag filter; saved with the screen like [searchChrome]. */
    val tagFilter = GalleryTagFilter(saved)

    // -------------------------------------------------------------------------
    // Service accessors (read-through to ServiceRegistry so the Scene does not
    // need to import ServiceRegistry directly)
    // -------------------------------------------------------------------------

    /** The app's [DownloadManager] singleton. */
    val downloadManager: DownloadManager
        get() = ServiceRegistry.dataModule.downloadManager

    /**
     * The `/api/search` inputs of one list load. Parcelable so a list scene can
     * keep the query it shows across recreation (see [GalleryListScene]).
     */
    @Parcelize
    data class SearchParams(
        val filter: String? = null,
        val category: String? = null,
        val sortby: String? = "date_added",
        val order: String? = "desc",
        val newonly: Boolean = false,
        val untaggedonly: Boolean = false
    ) : Parcelable

    // -------------------------------------------------------------------------
    // List loading
    // -------------------------------------------------------------------------

    private val loader = GalleryListLoader(viewModelScope, tanks = { tanks })

    /** The in-flight list load (tests). */
    internal val currentLoad: Job? get() = loader.current

    /**
     * Loads dense [page] of [query] for the list's paging state machine,
     * cancelling the load it supersedes; see [GalleryListLoader.load].
     */
    fun loadPage(query: GalleryListQuery, page: Int, deliver: (GalleryListLoad) -> Boolean) {
        loader.load(query, page, deliver)
    }

    // -------------------------------------------------------------------------
    // List screen state
    // -------------------------------------------------------------------------

    private val _listState = MutableStateFlow<GalleryListState>(GalleryListState.Idle)

    /**
     * The list screen: its loaded pages and what runs or failed (see
     * [GalleryListState]). Outlives the scene's view, so a rotation or a view
     * rebuilt from the back stack shows the same rows without a reload.
     */
    val listState: StateFlow<GalleryListState> = _listState.asStateFlow()

    // Buffered channel: an event sent while the view is stopped or gone
    // waits for the next collector (see ServerListViewModel._uiEvent).
    private val _listNotice = Channel<String>(Channel.BUFFERED)

    /** A failure of a load that kept the rows on screen: the scene toasts it. */
    val listNotice: Flow<String> = _listNotice.receiveAsFlow()

    private val _searchLanded = MutableStateFlow<SearchParams?>(null)

    /**
     * The `/api/search` inputs of the last load that landed for the list on
     * screen (a superseded load's never do): the reading context follows
     * them. A value, not an event, so a load landing while the list is
     * covered still reaches the scene when it shows again.
     */
    val searchLanded: StateFlow<SearchParams?> = _searchLanded.asStateFlow()

    private var lastTask = 0

    /**
     * Starts a list load of [kind] for [query]: page 0 for a (re)load, the
     * next page, or the last loaded page again. The answer lands in
     * [listState]; it supersedes any load still running.
     */
    fun loadList(kind: GalleryLoadKind, query: GalleryListQuery) {
        val pages = _listState.value.pages
        val page = when (kind) {
            GalleryLoadKind.NextPage -> pages.loadedPages
            GalleryLoadKind.LastPage -> maxOf(0, pages.loadedPages - 1)
            else -> 0
        }
        val task = ++lastTask
        // Before the load: a synchronous answer (no server) must find the task.
        _listState.update { GalleryListState.start(it, kind, task) }
        loader.load(query, page) { load -> onListLoad(task, load) }
    }

    /** The scene's first load: only when nothing was asked yet (a rotation keeps the list). */
    fun loadListIfIdle(query: GalleryListQuery) {
        if (_listState.value == GalleryListState.Idle) loadList(GalleryLoadKind.Initial, query)
    }

    /** Applies one outcome of load [task]; true when it is still the list's current load. */
    private fun onListLoad(task: Int, load: GalleryListLoad): Boolean {
        val current = _listState.value.awaitedTask == task
        when (load) {
            is GalleryListLoad.Page -> {
                if (!current) return false
                load.issued?.let { _searchLanded.value = it }
                _listState.update { GalleryListState.pageLoaded(it, task, load.rows, load.pageCount, load.emptyText) }
            }
            is GalleryListLoad.TankCovers -> editList { pages ->
                pages.rows.foldIndexed(pages) { index, acc, row ->
                    val url = load.thumbnailUrls[row.arcid]
                    if (url != null && row.thumbnailUrl != url) acc.replaceAt(index, row.copy(thumbnailUrl = url)) else acc
                }
            }
            is GalleryListLoad.Failed -> if (current) fail(task, friendlyError(appContext(), load.error))
            is GalleryListLoad.FailedWith -> if (current) fail(task, appContext().getString(load.message))
        }
        return current
    }

    private fun fail(task: Int, message: String) {
        val before = _listState.value
        val after = GalleryListState.failed(before, task, message)
        _listState.value = after
        if (after is GalleryListState.Content) _listNotice.trySend(message)
    }

    private fun appContext() = ServiceRegistry.appModule.getContext()

    /** Edits the loaded rows in place (a deletion, a rating, a merge); see [GalleryListState.edited]. */
    fun editList(edit: (GalleryPages) -> GalleryPages) {
        _listState.update { GalleryListState.edited(it, edit) }
    }

    // -------------------------------------------------------------------------
    // Download state observation
    // -------------------------------------------------------------------------

    /**
     * Sealed interface for download events relevant to the gallery list.
     * The Scene observes these to refresh specific adapter items.
     */
    sealed interface DownloadEvent {
        /** Broad change (add/remove/reload/change); refresh all visible items. */
        data object BulkChanged : DownloadEvent
    }

    private val _downloadEvent = MutableSharedFlow<DownloadEvent>(extraBufferCapacity = 16)

    /** Emitted when download state changes. Observe to update adapter items. */
    val downloadEvent: SharedFlow<DownloadEvent> = _downloadEvent.asSharedFlow()

    private var observingDownloads = false

    /**
     * Follow which archives are downloaded (Room) and emit [DownloadEvent.BulkChanged]
     * when that set changes, or when the in-memory download list (which the
     * badge reads) finishes loading. The list's only download-dependent pixel
     * is the "downloaded" badge, so progress and state changes of a download
     * already in the set are not reported. Safe to call multiple times; only
     * the first call takes effect.
     */
    fun startObservingDownloads() {
        if (observingDownloads) return
        observingDownloads = true
        viewModelScope.launch {
            downloadBadgeChanges(
                downloadManager.observeDownloadStates().map { it.keys },
                downloadManager.loadState,
            ).collect { _downloadEvent.tryEmit(DownloadEvent.BulkChanged) }
        }
    }

    // -------------------------------------------------------------------------
    // Archive upload (pre-upload dedup + determinate progress)
    // -------------------------------------------------------------------------

    /**
     * UI state for the archive upload flow. The Scene renders a determinate
     * progress dialog from [Preparing]/[Uploading] and a one-shot tip from the
     * terminal states ([DuplicateSkipped]/[Success]/[Failed]), then calls
     * [resetUploadState] to return to [Idle].
     */
    sealed interface UploadUiState {
        data object Idle : UploadUiState

        /** Reading the leading bytes and probing the server for a duplicate. */
        data object Preparing : UploadUiState

        /** The archive already exists on the server; the upload was skipped. */
        data class DuplicateSkipped(val arcid: String) : UploadUiState

        /** Transferring bytes; [percent] is 0..100. */
        data class Uploading(val percent: Int) : UploadUiState

        data class Success(val arcid: String) : UploadUiState

        /** [error] is mapped to a localized message by the Scene (it has a Context). */
        data class Failed(val error: Exception) : UploadUiState
    }

    /**
     * Everything the upload needs from the picked content [android.net.Uri],
     * resolved on the Android side so this ViewModel stays Context-free.
     * [openStream] must open a *fresh* stream each call (it is invoked twice:
     * once to fingerprint the leading bytes, once to copy the full file).
     */
    class UploadRequest(
        val displayName: String,
        val cacheDir: File,
        val openStream: () -> InputStream?
    )

    private val _uploadState = MutableStateFlow<UploadUiState>(UploadUiState.Idle)

    /** Observe to drive the upload progress dialog and result tips. */
    val uploadState: StateFlow<UploadUiState> = _uploadState.asStateFlow()

    private var uploadJob: Job? = null

    /**
     * Upload an archive through [ArchiveUploadService]: a confirmed duplicate
     * ends in [UploadUiState.DuplicateSkipped] without a transfer; otherwise
     * the file is uploaded with byte-level [UploadUiState.Uploading] progress.
     */
    fun uploadArchive(req: UploadRequest) {
        if (uploadJob?.isActive == true) return // ignore re-entrant taps while busy
        uploadJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                _uploadState.value = UploadUiState.Preparing
                // Both calls go to the server that was active when the upload started.
                val conn = ServerConnections.active() ?: throw IOException("No server configured")
                val outcome = ArchiveUploadService.upload(conn, req.displayName, req.cacheDir, req.openStream) {
                    _uploadState.value = UploadUiState.Uploading(it)
                }
                _uploadState.value = if (outcome.duplicate) {
                    UploadUiState.DuplicateSkipped(outcome.arcid)
                } else {
                    UploadUiState.Success(outcome.arcid)
                }
            } catch (e: CancellationException) {
                _uploadState.value = UploadUiState.Idle
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Upload failed", e)
                _uploadState.value = UploadUiState.Failed(e)
            }
        }
    }

    /** Cancel an in-flight upload (e.g. the user dismissed the progress dialog). */
    fun cancelUpload() {
        uploadJob?.cancel()
    }

    /** Return to [UploadUiState.Idle] after the Scene has handled a terminal state. */
    fun resetUploadState() {
        _uploadState.value = UploadUiState.Idle
    }

    // -------------------------------------------------------------------------
    // Batch operations (multi-select)
    // -------------------------------------------------------------------------

    /** One archive that failed within a batch, with a display-ready reason. */
    data class BatchFailure(val arcid: String, val title: String, val reason: String)

    /** Aggregate outcome of a [runBatch] / [runBatchDownload] invocation. */
    data class BatchResult(
        val op: BatchOp,
        val succeeded: List<String>,
        val failed: List<BatchFailure>,
        /**
         * Download batches only: arcids skipped because their download row is
         * already FINISH ([com.lanraragi.reader.download.DownloadEntryGate]).
         * Not queued, not failed — surfaced as "already downloaded" feedback.
         */
        val alreadyLocal: List<String> = emptyList(),
        /**
         * Tank adds only: arcids skipped because the picker saw them already
         * in the tank ([BatchOp.AddToTankoubon.knownMembers]).
         */
        val alreadyMembers: List<String> = emptyList(),
        /** [BatchOp.SortTanks] only: tankId → member order before the sort, for undo. */
        val tankUndoOrders: Map<String, List<String>> = emptyMap(),
        /** Tank adds only: the tank is in title order afterwards (the feedback says so). */
        val tankSorted: Boolean = false,
    )

    private val _batchProgress = MutableStateFlow<Pair<Int, Int>?>(null)

    /** Done-to-total progress of the running batch; null = idle. */
    val batchProgress: StateFlow<Pair<Int, Int>?> = _batchProgress.asStateFlow()

    private val _batchResultEvent = MutableSharedFlow<BatchResult>(extraBufferCapacity = 4)

    /** One-shot aggregate result of a finished batch. */
    val batchResultEvent: SharedFlow<BatchResult> = _batchResultEvent.asSharedFlow()

    /**
     * The server that owns an archive (by its source profile id). Injectable
     * so unit tests can point batches at a MockWebServer without registering
     * server profiles; production always uses [ServerConnections.forProfile]
     * (cross-server rule: source context is per item, never blanket-active).
     */
    internal var connectionFor: suspend (Long) -> ServerConnection = { profileId ->
        ServerConnections.forProfile(profileId)
    }

    /** Where batch writes run: the process scope, so they outlive this screen. Replaceable for tests. */
    internal var batchWrites = ListBatchWrites()

    /**
     * Batch download is main-thread queueing through
     * [DownloadRequests.enqueueBatch]: one batch write for the selection,
     * [com.lanraragi.reader.download.DownloadService] brought up for the session, and rows already FINISH
     * gated out ([com.lanraragi.reader.download.DownloadEntryGate]) instead
     * of re-queued — arcid is a content hash, so the selection may contain
     * archives downloaded through another profile of the same server, and a
     * re-queue against an unreachable source URL would flip them to FAILED.
     * No IO hop or fault isolation is needed here.
     */
    fun runBatchDownload(archives: List<Archive>, downloadManager: DownloadManager) {
        val batch = DownloadRequests.enqueueBatch(ServiceRegistry.appModule.getContext(), downloadManager, archives)
        _batchResultEvent.tryEmit(
            BatchResult(
                BatchOp.Download,
                batch.queued.map { it.arcid },
                emptyList(),
                alreadyLocal = batch.alreadyLocal,
            )
        )
    }

    /**
     * Run a network batch operation over [archives] with bounded concurrency
     * ([BATCH_CONCURRENCY]) and per-item fault isolation: one failing item is
     * reported in [BatchResult.failed] without aborting the rest.
     */
    fun runBatch(op: BatchOp, archives: List<Archive>) {
        require(op != BatchOp.Download) { "use runBatchDownload" }
        if (op is BatchOp.AddToTankoubon) {
            // The server appends tank members in call order — Semaphore(4)
            // would scramble it, so this op runs strictly sequentially.
            runBatchSequential(op, archives)
            return
        }
        // API-level re-entrancy guard: the UI also disables batch actions while
        // a run is in flight, but reject overlapping runs here too.
        if (_batchProgress.value != null) return
        // Published synchronously (before the launch) so the guard above is
        // effective for back-to-back calls within the same frame.
        _batchProgress.value = 0 to archives.size
        val undoOrders = ConcurrentHashMap<String, List<String>>()
        viewModelScope.launch {
            try {
                // On the process scope: closing the list must not cut the batch in half.
                val outcomes = batchWrites.run { runParallel(op, archives, undoOrders) }
                _batchResultEvent.tryEmit(
                    BatchResult(
                        op = op,
                        succeeded = outcomes.filter { it.second == null }.map { it.first },
                        failed = outcomes.mapNotNull { it.second },
                        tankUndoOrders = undoOrders.toMap(),
                    )
                )
            } finally {
                // Progress must never stay stuck non-null, even if the batch is
                // wait is cancelled (viewModelScope teardown) or a future executeOne
                // change lets an exception escape the per-item catch.
                _batchProgress.value = null
            }
        }
    }

    /** [runBatch]'s items with [BATCH_CONCURRENCY] in flight; arcid to its failure (null = success). */
    private suspend fun runParallel(
        op: BatchOp,
        archives: List<Archive>,
        undoOrders: MutableMap<String, List<String>>,
    ): List<Pair<String, BatchFailure?>> = coroutineScope {
        val semaphore = Semaphore(BATCH_CONCURRENCY)
        val done = AtomicInteger(0)
        archives.map { archive ->
            async(Dispatchers.IO) {
                semaphore.withPermit {
                    val outcome = try {
                        executeOne(op, archive, undoOrders)
                        null // success
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (e: Exception) {
                        BatchFailure(archive.arcid, archive.title, e.message ?: "unknown")
                    }
                    // Monotonic publication: concurrent items finish out of
                    // order — never let the visible counter go backwards.
                    // Only advance a live pair: null (batch already ended or
                    // cancelled) stays null, never revived by a straggler item.
                    // The synchronous `0 to size` publish in runBatch guarantees
                    // the first item compares against a live 0-pair, not null.
                    val d = done.incrementAndGet()
                    _batchProgress.update { cur ->
                        if (cur != null && d > cur.first) d to archives.size else cur
                    }
                    archive.arcid to outcome
                }
            }
        }.awaitAll()
    }

    /**
     * Ordered variant of [runBatch] for ops where call order is meaningful
     * (tank membership append order = server display order). Same
     * re-entrancy guard, progress publication and result emission. Members
     * are appended in title order ([TankMemberOrderOps.sortByTitle], owner
     * decision 2026-11-29), so a new tank starts sorted and its seeded cover
     * is the first episode; afterwards a tank that was already sorted gets
     * them slotted in ([TankMemberPlacement]).
     */
    private fun runBatchSequential(op: BatchOp, selected: List<Archive>) {
        if (_batchProgress.value != null) return
        val known = (op as? BatchOp.AddToTankoubon)?.knownMembers.orEmpty()
        val (alreadyMembers, unsorted) = selected.partition { it.arcid in known }
        val archives = inTitleOrder(unsorted)
        _batchProgress.value = 0 to archives.size
        viewModelScope.launch {
            val failed = mutableListOf<BatchFailure>()
            val succeeded = mutableListOf<String>()
            var tankSorted = false
            try {
                batchWrites.run {
                    archives.forEachIndexed { i, archive ->
                        try {
                            withContext(Dispatchers.IO) { executeOne(op, archive) }
                            succeeded.add(archive.arcid)
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            failed.add(BatchFailure(archive.arcid, archive.title, e.message ?: "unknown"))
                        }
                        _batchProgress.value = (i + 1) to archives.size
                    }
                    if (op is BatchOp.AddToTankoubon) {
                        seedTankCoverIfNeeded(op, succeeded, archives)
                        tankSorted = placeAddedMembers(op, succeeded, archives)
                        syncTankTagsAfterAdd(op, succeeded, archives)
                    }
                }
                _batchResultEvent.tryEmit(
                    BatchResult(
                        op = op, succeeded = succeeded, failed = failed,
                        alreadyMembers = alreadyMembers.map { it.arcid },
                        tankSorted = tankSorted,
                    )
                )
            } finally {
                _batchProgress.value = null
            }
        }
    }

    /**
     * Best-effort cover seed after the first successful append(s) into a
     * previously-empty tank. The server's append endpoint never queues
     * thumbnail generation (only the whole-archives-list JSON PUT and a
     * first-member removal do), so an append-populated tank would serve the
     * placeholder cover forever. Mirrors the web client, where a tank built
     * from a selection ends up with its first member's cover. Failures are
     * swallowed: the membership writes already succeeded and the cover is
     * cosmetic.
     */
    private suspend fun seedTankCoverIfNeeded(
        op: BatchOp.AddToTankoubon,
        succeeded: List<String>,
        archives: List<Archive>,
    ) {
        if (!op.wasEmpty) return
        val firstAdded = succeeded.firstOrNull() ?: return
        val profileId = archives.firstOrNull { it.arcid == firstAdded }?.serverProfileId ?: return
        try {
            withContext(Dispatchers.IO) {
                ListBatchOps.seedTankCover(connectionFor(profileId), op.tankId)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ignored: Exception) {
            // Cosmetic — see KDoc.
        }
    }

    /** [archives] in [TankMemberOrderOps.sortByTitle] order. */
    private fun inTitleOrder(archives: List<Archive>): List<Archive> {
        val byId = archives.associateBy { it.arcid }
        if (byId.size != archives.size) return archives // duplicate ids: keep the selection as it is
        return TankMemberOrderOps.sortByTitle(archives.map { it.arcid }) { byId.getValue(it).title }.map(byId::getValue)
    }

    /** Sorted-tank placement after the appends; replaceable for tests. */
    internal var tankPlacement = TankMemberPlacement()

    /**
     * Whether the tank is in title order after the batch: a new tank is
     * (its members went in sorted) once it holds two or more; an existing one
     * when [TankMemberPlacement] found it sorted. Best-effort: a failed
     * placement leaves the appended order and reports false.
     */
    private suspend fun placeAddedMembers(
        op: BatchOp.AddToTankoubon,
        succeeded: List<String>,
        archives: List<Archive>,
    ): Boolean {
        if (op.wasEmpty) return succeeded.size > 1
        val first = succeeded.firstOrNull() ?: return false
        val profileId = archives.firstOrNull { it.arcid == first }?.serverProfileId ?: return false
        return try {
            withContext(Dispatchers.IO) { tankPlacement.placeAdded(connectionFor(profileId), op.tankId, succeeded) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ignored: Exception) {
            false
        }
    }

    /** Tank tag materialization seam (spec 2026-09-22 §5.2 "add"); replaceable for tests. */
    internal var tankTagSyncAfterAdd: suspend (client: okhttp3.OkHttpClient, baseUrl: String, tankId: String) -> Boolean =
        { client, baseUrl, tankId -> TankTagSyncer.afterAdd(client, baseUrl, tankId) }

    /** Static-category promotion seam (spec 2026-09-22 §6 "add"); replaceable for tests. */
    internal var tankCategorySyncAfterAdd: suspend (
        client: okhttp3.OkHttpClient, baseUrl: String, tankId: String, tankName: String, added: List<String>,
    ) -> Boolean = { client, baseUrl, tankId, tankName, added ->
        TankCategorySyncer.afterAdd(client, baseUrl, tankId, tankName, added)
    }

    /**
     * After the appends landed: the tank's own tags become `tank ∪ members`
     * (best-effort, one write per batch; failures surface as the shell's
     * Snackbar, never as a batch failure).
     */
    private suspend fun syncTankTagsAfterAdd(
        op: BatchOp.AddToTankoubon,
        succeeded: List<String>,
        archives: List<Archive>,
    ) {
        val first = succeeded.firstOrNull() ?: return
        val profileId = archives.firstOrNull { it.arcid == first }?.serverProfileId ?: return
        try {
            withContext(Dispatchers.IO) {
                val conn = connectionFor(profileId)
                tankTagSyncAfterAdd(conn.client, conn.baseUrl, op.tankId)
                tankCategorySyncAfterAdd(conn.client, conn.baseUrl, op.tankId, op.tankName, succeeded)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (ignored: Exception) {
            // Best-effort: the syncer already reported; the batch result stands.
        }
    }

    /** Tank list reads and writes; replaceable for tests. */
    internal var tanks: TankRepository = TankRepository(TankMembershipSyncFactory.runnerSafely()::sync)

    /**
     * Tank mode's create: an empty tank named [name] on the active server.
     * Failures propagate (the caller maps them to a tip).
     * @return false when no server is configured (nothing was sent)
     */
    suspend fun createTank(name: String): Boolean {
        val conn = ServerConnections.active() ?: return false
        tanks.create(conn, name)
        return true
    }

    /** Warms the tag cache behind the search bar's suggestions; a failed fetch keeps the stale list. */
    suspend fun warmTagSuggestions() {
        // The stats body can be several MB: the shared client's 30s call cap
        // would truncate it on slow links.
        withContext(Dispatchers.IO) { LRRTagCache.getTags(ServiceRegistry.networkModule.largeFileClient) }
    }

    /** Undo of a [BatchOp.SortTanks] run: PUT each previous order back (best-effort per tank). */
    fun restoreTankOrders(orders: Map<String, List<String>>, profileId: Long) {
        viewModelScope.launch {
            batchWrites.run {
                val conn = connectionFor(profileId)
                for ((tankId, order) in orders) {
                    try {
                        tanks.putOrder(conn, tankId, order)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (ignored: Exception) {
                        Log.w(TAG, "tank order restore failed")
                    }
                }
            }
        }
    }

    /** One item of a batch, on the archive's own server; throws when its write fails. */
    private suspend fun executeOne(
        op: BatchOp,
        archive: Archive,
        undoOrders: MutableMap<String, List<String>> = mutableMapOf(),
    ) = ListBatchOps.execute(op, connectionFor(archive.serverProfileId), archive, tanks, undoOrders)

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    override fun onCleared() {
        super.onCleared()
    }

    companion object {
        private const val TAG = "GalleryListViewModel"
        private const val KEY_SEARCH_CHROME = "search_chrome"

        /** Max archives processed in parallel by [runBatch]. */
        private const val BATCH_CONCURRENCY = 4
    }
}

/**
 * When the gallery list's "downloaded" badges must be re-bound: the set of
 * downloaded arcids changed, or the in-memory download list the badge reads
 * finished loading (Room can hold the whole set before it lands, and a list
 * bound in between shows no badges). The state the list was bound with is
 * not a change.
 */
internal fun downloadBadgeChanges(
    downloadedArcids: Flow<Set<String>>,
    loadState: Flow<DownloadLoadState>,
): Flow<Unit> =
    combine(downloadedArcids, loadState.map { it !is DownloadLoadState.Loading }) { keys, loaded -> keys to loaded }
        .distinctUntilChanged()
        .drop(1)
        .map { }
