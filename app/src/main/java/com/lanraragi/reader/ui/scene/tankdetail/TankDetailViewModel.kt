package com.lanraragi.reader.ui.scene.tankdetail

import com.lanraragi.reader.event.AppEventBus
import com.lanraragi.reader.event.ArchiveRatingChangedEvent
import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.cover.TankCoverCacheStamp
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.server.TankoubonSupportGate
import com.lanraragi.reader.server.tracksProgress
import com.lanraragi.reader.client.api.friendlyError
import com.lanraragi.reader.server.resolveSourceBaseUrl
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.domain.TagGroup
import com.lanraragi.reader.domain.mergeRatingIntoTags
import com.lanraragi.reader.domain.parseLrrTagString
import com.lanraragi.reader.domain.parseRatingFromTags
import com.lanraragi.reader.dao.TankGroupReconciler
import com.lanraragi.reader.download.TankMembershipSync
import com.lanraragi.reader.reading.TankPageMath
import com.lanraragi.reader.reading.TankProgress
import com.lanraragi.reader.tankoubon.TankCategorySyncer
import com.lanraragi.reader.tankoubon.TankRepository
import com.lanraragi.reader.tankoubon.TankMemberTags
import com.lanraragi.reader.ui.TankMembershipSyncFactory
import com.lanraragi.reader.domain.FavoriteState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

/**
 * ViewModel for the tankoubon DETAIL page (spec 2026-09-22 §4): the page
 * that makes a tank look like a single archive. Loads
 * `GET /api/tankoubons/{id}/full` into a [TankDetailState] (members in
 * `archives` order, page totals/offsets, the tank's OWN tags and rating)
 * and the static-category heart state; when the fetch fails it falls back
 * to the downloaded-tank snapshot (`TANK_DOWNLOAD_GROUP` + member
 * `archive_json`) as an OFFLINE state with editing disabled.
 *
 * Member management (rename / reorder / remove / cover) stays in
 * [com.lanraragi.reader.ui.scene.tankdetail.TankMembersViewModel]; this class
 * only owns what the detail page renders.
 */
class TankDetailViewModel(
    /** The base URL of the server that owns the tank, by profile id. */
    private val baseUrlResolver: suspend (Long) -> String = { id ->
        resolveSourceBaseUrl(id, ServiceRegistry.dataModule.profileLookupCache)
    },
    /** The tank as downloaded, for when the server does not answer; null when it is not downloaded. */
    private val offlineSource: suspend (tankId: String, profileId: Long) -> OfflineTank? = ::downloadedTank,
    private val client: () -> OkHttpClient = { ServiceRegistry.networkModule.okHttpClient },
    private val appContext: () -> Context = { ServiceRegistry.appModule.getContext() },
    /** Membership follow (spec 2026-09-21 §1/§3), fed after a successful online load. */
    private val membershipSync: TankMembershipSyncFactory.Runner = TankMembershipSyncFactory.runnerSafely(),
) : ViewModel() {

    internal var returningFromMembers = false

    /** Immutable render model of a loaded tank. */
    data class TankDetailState(
        val tankId: String,
        val profileId: Long,
        /** Source base URL; null in offline mode when resolution failed. */
        val baseUrl: String?,
        val name: String,
        val summary: String?,
        /** Raw tank tag string as the server holds it ("" when none). */
        val tags: String,
        /** Ordered members (server `archives` order), mapped with source context. */
        val members: List<Archive>,
        /** The SERVER's global 1-indexed reading progress (0/1 = nothing meaningful). */
        val progress: Int,
        /** True = built from the local download snapshot; rating/category/tag editing disabled. */
        val offline: Boolean,
        /** First member as cover stand-in when the server reported no generated cover; null otherwise. */
        val coverFallbackMember: Archive?,
        /** When [progress] was fetched (epoch millis); pages read on this device later win over it. */
        val progressAt: Long = 0L,
    ) {
        /** The server progress snapshot; [TankProgress.current1] turns it into the page to show. */
        val serverProgress: TankProgress.Server get() = TankProgress.Server(progress, progressAt)

        val memberIds: List<String> = members.map { it.arcid }

        /** Prefix-sum global page offsets, see [TankPageMath.pageOffsets]. */
        val pageOffsets: List<Int> = TankPageMath.pageOffsets(members.map { it.pagecount })

        val totalPages: Int = pageOffsets.last()

        val memberCount: Int = members.size

        /** The tank's own rating (its `rating:` tag), never derived from members. */
        val rating: Float = parseRatingFromTags(tags)

        /**
         * The tank's own tags grouped by namespace for the chips and the
         * edit dialog — ALL of them, rating included: the dialog PUTs the
         * whole string back, so hiding a namespace here would drop it on save.
         */
        val tagGroups: List<TagGroup> = parseLrrTagString(tags).map { (ns, values) -> TagGroup(ns, values) }

        /** Read-only: the members' tags the tank does not hold itself, see [TankMemberTags]. */
        val memberTagGroups: List<TagGroup> = TankMemberTags.of(tags, members)
    }

    /** Snapshot of a downloaded tank used when the server is unreachable. */
    data class OfflineTank(val name: String, val members: List<Archive>)

    /** Load lifecycle; [state] is only non-null in [Loaded]. */
    sealed interface LoadState {
        data object Idle : LoadState
        data object Loading : LoadState
        data object Loaded : LoadState

        /** The source server lacks the 0.9.8 tankoubon routes and nothing is downloaded. */
        data object Unsupported : LoadState
        data class Error(val message: String) : LoadState
    }

    // -------------------------------------------------------------------------
    // Identity (set once by init)
    // -------------------------------------------------------------------------

    /** LANraragi tank id (TANK_-prefixed); set once by [init]. */
    var tankId: String = ""
        private set

    /** Source profile that owns this tank; set once by [init]. */
    var profileId: Long = 0L
        private set

    /** Name from the nav arg, for an instant toolbar title before [load] lands. */
    var seedName: String = ""
        private set

    private var initialized = false

    // -------------------------------------------------------------------------
    // State
    // -------------------------------------------------------------------------

    private val _state = MutableStateFlow<TankDetailState?>(null)

    /** Loaded tank; null until the first successful (online or offline) load. */
    val state: StateFlow<TankDetailState?> = _state.asStateFlow()

    private val _loadState = MutableStateFlow<LoadState>(LoadState.Idle)
    val loadState: StateFlow<LoadState> = _loadState.asStateFlow()

    private val _favoriteState = MutableStateFlow<FavoriteState?>(null)

    /**
     * Static-category membership of the TANK id (null = unknown / not yet
     * resolved / offline). Dynamic categories are ignored: they match
     * server-side and cannot be toggled.
     */
    val favoriteState: StateFlow<FavoriteState?> = _favoriteState.asStateFlow()

    private var loadJob: Job? = null

    // Buffered channel: an event sent while the view is stopped or gone
    // waits for the next collector (see ServerListViewModel._uiEvent).
    private val _ratingError = Channel<String>(Channel.BUFFERED)

    /** A rating PUT failed (already rolled back); carries the user-facing message. */
    val ratingError: Flow<String> = _ratingError.receiveAsFlow()

    private var ratingJob: Job? = null

    /** One-shot outcomes of the overflow operations. */
    sealed interface Event {
        /** The tank was deleted server-side; the scene closes itself. */
        data object Deleted : Event
        data class Error(val message: String) : Event
    }

    // Buffered channel: an event sent while the view is stopped or gone
    // waits for the next collector (see ServerListViewModel._uiEvent).
    private val _events = Channel<Event>(Channel.BUFFERED)
    val events: Flow<Event> = _events.receiveAsFlow()

    // -------------------------------------------------------------------------
    // Seams (production defaults; replaceable for tests)
    // -------------------------------------------------------------------------

    /** Static-category promotion seam (spec 2026-09-22 §6): reset. */
    internal var resetCategoriesOp: suspend (OkHttpClient, String, String, String, List<String>) -> Boolean =
        { client, url, id, name, members -> TankCategorySyncer.reset(client, url, id, name, members) }

    /** The tank's server reads and writes, and its delete sequence. Its list-load membership sync is unused here. */
    internal var tanks = TankRepository(TankMembershipSyncFactory.runnerSafely()::sync)

    /**
     * The tank's source server: [profileId] at [url]. Built from the
     * [baseUrlResolver] result rather than `ServerConnections.forProfile`,
     * so tests can point the resolver at a mock.
     */
    private fun connection(url: String) = ServerConnection(profileId, url, client())

    // -------------------------------------------------------------------------
    // API
    // -------------------------------------------------------------------------

    /**
     * Applies the nav args. Idempotent: only the FIRST call wins, so a view
     * recreation over a retained ViewModel keeps the loaded state intact.
     */
    fun init(tankId: String, name: String, profileId: Long) {
        if (initialized) return
        initialized = true
        this.tankId = tankId
        this.profileId = profileId
        this.seedName = name
    }

    /**
     * Fetches the tank; a repeated call cancels the in-flight one
     * (last-write-wins). Online success publishes [LoadState.Loaded] with an
     * online [TankDetailState] and then resolves the category heart; any
     * fetch failure tries [offlineSource] first and only reports
     * [LoadState.Unsupported] (404, gate flipped) or [LoadState.Error] when
     * nothing is downloaded.
     */
    fun load() {
        _loadState.value = LoadState.Loading
        loadJob?.cancel()
        loadJob = viewModelScope.launch(Dispatchers.IO) {
            var url: String? = null
            try {
                url = baseUrlResolver(profileId)
                val conn = connection(url)
                val online = fetchOnline(conn)
                _state.value = online
                _loadState.value = LoadState.Loaded
                syncMembership(url, online)
                resolveFavorite(conn)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val unsupported = url != null && TankoubonSupportGate.markFrom(url, e)
                val snapshot = loadOfflineQuietly()
                if (snapshot != null && snapshot.members.isNotEmpty()) {
                    _favoriteState.value = null
                    _state.value = TankDetailState(
                        tankId = tankId,
                        profileId = profileId,
                        baseUrl = url,
                        name = snapshot.name,
                        summary = null,
                        tags = "",
                        members = snapshot.members,
                        progress = 0,
                        offline = true,
                        coverFallbackMember = null,
                    )
                    _loadState.value = LoadState.Loaded
                } else if (unsupported) {
                    _loadState.value = LoadState.Unsupported
                } else {
                    Log.e(TAG, "Failed to load tankoubon detail", e)
                    _loadState.value = LoadState.Error(friendlyError(appContext(), e))
                }
            }
        }
    }

    /**
     * Applies the outcome of the category dialog (spec 2026-09-22 §4.3) to
     * the heart without waiting for the next `/api/categories` round trip.
     */
    fun updateFavoriteState(state: FavoriteState) {
        _favoriteState.value = state
    }

    /**
     * Sets the tank's OWN rating (spec 2026-09-22 §4.2): the `rating:` slot
     * of the tank tag string is replaced via [mergeRatingIntoTags] and the
     * whole string PUT as `metadata.tags`. Optimistic — [state] shows the
     * new rating at once — with rollback to the previous tag string plus a
     * [ratingError] on failure. Ignored offline, and a no-op when the value
     * already matches (saves the round trip). Never touches member ratings.
     *
     * The merge base is this page's loaded tag string (kept current by the
     * page's own tag edits), not a fresh fetch: `/full` is the only GET and
     * would re-download every member's metadata per star tap.
     */
    fun submitRating(rating: Float) {
        val current = _state.value ?: return
        if (current.offline) return
        val url = current.baseUrl ?: return
        val previousTags = current.tags
        val next = rating.coerceIn(0f, MAX_STARS)
        if (current.rating.coerceAtLeast(0f) == next) return
        val merged = mergeRatingIntoTags(previousTags, next)
        _state.value = current.copy(tags = merged)
        ratingJob?.cancel()
        ratingJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                tanks.setTags(connection(url), tankId, merged)
                AppEventBus.postArchiveRatingChangedEvent(ArchiveRatingChangedEvent(tankId, next))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Tank rating PUT failed; rolling back", e)
                _state.update { s -> if (s != null && s.tags == merged) s.copy(tags = previousTags) else s }
                _ratingError.trySend(friendlyError(appContext(), e))
            }
        }
    }

    /**
     * Clears the tank's OWN tags, keeping its rating (shown as the stars,
     * not as a chip), then reloads server truth. The members' tags are
     * untouched. Ignored offline; a failed write is reported as
     * [Event.Error].
     */
    fun clearOwnTags() {
        val current = _state.value ?: return
        val url = current.baseUrl ?: return
        if (current.offline) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                tanks.setTags(connection(url), tankId, mergeRatingIntoTags("", current.rating))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.trySend(Event.Error(friendlyError(appContext(), e)))
            }
            load()
        }
    }

    /**
     * 「分类重置为成员并集」 (spec 2026-09-22 §6): the tank's static
     * categories become the members' union, then server truth is reloaded.
     * Ignored offline; a failed write is reported by the syncer's Snackbar.
     */
    fun resetCategories() {
        val current = _state.value ?: return
        val url = current.baseUrl ?: return
        if (current.offline) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                resetCategoriesOp(client(), url, tankId, current.name, current.memberIds)
            } catch (e: CancellationException) {
                throw e
            } catch (ignored: Exception) {
                // Best-effort: the syncer already reported.
            }
            load()
        }
    }

    /**
     * Deletes the tank server-side (never its archives) with
     * [TankRepository.delete], whose sequence outlives this page, then emits
     * [Event.Deleted]. Ignored offline.
     */
    fun deleteTank() {
        val current = _state.value ?: return
        val url = current.baseUrl ?: return
        if (current.offline) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                tanks.delete(connection(url), tankId, current.name)
                _events.trySend(Event.Deleted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _events.trySend(Event.Error(friendlyError(appContext(), e)))
            }
        }
    }

    // -------------------------------------------------------------------------
    // Internals
    // -------------------------------------------------------------------------

    private suspend fun fetchOnline(conn: ServerConnection): TankDetailState {
        // Members in `archives` order with this tank's source context.
        // Taken before the request: a page read here while it runs is newer.
        val fetchedAt = System.currentTimeMillis()
        val (tank, members) = tanks.detail(conn, tankId)
        val fallback = resolveCoverFallback(conn, members)
        // Fresh server truth — revalidate the cover before publishing so the
        // header bind already sees the new stamp.
        TankCoverCacheStamp.revalidate(tankId, tank.archives)
        return TankDetailState(
            tankId = tankId,
            profileId = profileId,
            baseUrl = conn.baseUrl,
            name = tank.name,
            summary = tank.summary,
            tags = tank.tags.orEmpty(),
            members = members,
            // A server that does not track progress reports a stale value: none.
            progress = if (tracksProgress(conn)) tank.progress else 0,
            offline = false,
            coverFallbackMember = fallback,
            progressAt = fetchedAt,
        )
    }

    /**
     * Heart = membership of the TANK id in any STATIC category (dynamic
     * ones are skipped, as for archives). Failure is non-fatal: the prior
     * state is kept rather than blinking to "not favorited".
     */
    private suspend fun resolveFavorite(conn: ServerConnection) {
        try {
            val names = tanks.staticCategoryNames(conn, tankId)
            _favoriteState.value = if (names.isEmpty()) {
                FavoriteState(isFavorited = false, name = null)
            } else {
                FavoriteState(isFavorited = true, name = names.first())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Failed to query categories for the tank heart")
        }
    }

    private suspend fun loadOfflineQuietly(): OfflineTank? = try {
        offlineSource(tankId, profileId)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "Offline tank snapshot unavailable")
        null
    }

    /**
     * Probe for a generated cover; a missing one (the probe also queues
     * server-side generation) elects the first member as the stand-in.
     * Probe failure or an empty tank keep the normal tank route.
     */
    private suspend fun resolveCoverFallback(conn: ServerConnection, members: List<Archive>): Archive? {
        val first = members.firstOrNull() ?: return null
        val hasCover = try {
            tanks.hasCover(conn, tankId)
        } catch (ce: CancellationException) {
            throw ce
        } catch (ignored: Exception) {
            true
        }
        return if (hasCover) null else first
    }

    private fun syncMembership(url: String, s: TankDetailState) {
        val truth = listOf(TankMembershipSync.TankTruth(tankId, s.name, s.memberIds, s.progress, s.totalPages))
        viewModelScope.launch(Dispatchers.IO) {
            try {
                membershipSync.sync(profileId, url, truth)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "tank membership sync failed")
            }
        }
    }

    companion object {
        private const val TAG = "TankDetailViewModel"
        private const val MAX_STARS = 5f

        /**
         * The downloaded-tank group of ([tankId], [profileId]) with its members
         * rebuilt from the member rows' `archive_json` snapshots, in group
         * order; null when the tank is not downloaded.
         */
        private suspend fun downloadedTank(tankId: String, profileId: Long): OfflineTank? {
            val data = ServiceRegistry.dataModule
            val group = data.downloadDbRepository.getTankGroup(tankId, profileId)
            if (group == null || group.serverProfileId != profileId) return null
            val downloads = data.downloadDbRepository.getTankMemberArchives(tankId, profileId).associateBy { it.arcid }
            val members = TankGroupReconciler.decode(group.memberIdsJson).mapNotNull { id ->
                data.historyRepository.getArchiveSnapshot(id, profileId) ?: downloads[id]?.let {
                    when {
                        it.serverProfileId == profileId -> it
                        com.lanraragi.reader.download.LocalArchiveVerifier.canShare(id, it.serverProfileId, it.pagecount) ->
                            it.copy(serverProfileId = profileId, progress = 0, lastreadtime = 0L)
                        else -> null
                    }
                }
            }
            return OfflineTank(group.name, members)
        }
    }
}
