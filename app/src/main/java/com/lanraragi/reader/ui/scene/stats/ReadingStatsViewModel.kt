package com.lanraragi.reader.ui.scene.stats

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.friendlyError
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.dao.HistoryStatsRow
import com.lanraragi.reader.dao.ProfileRepository
import com.lanraragi.reader.server.ServerCapabilityCache
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.server.excludedNamespaces
import com.lanraragi.reader.stats.ReadingStatsCalculator
import com.lanraragi.reader.stats.TagCategory
import com.lanraragi.reader.stats.TagPreferenceCalculator
import com.lanraragi.reader.ui.list.ListScreenState
import com.lanraragi.reader.widget.effectiveSourceProfileId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The tags the history of the active server, [serverName], prefers; none when it has no tagged history. */
data class TagPreference(val serverName: String, val categories: List<TagCategory>)

/**
 * Loads the snapshot reading statistics (issue #18): cross-profile history
 * rows + profile names on IO, derived by the pure [ReadingStatsCalculator].
 * The preferred tags count the active server's history only, since a tap on
 * one searches that server.
 *
 * Offline by design: the only network touch is [fetchExcluded], a
 * best-effort `/api/info` fired once per server when its
 * `excluded_namespaces` were never observed ([cachedExcluded]). Nothing waits
 * for it: the tags are shown without it, then filtered again.
 */
class ReadingStatsViewModel(
    private val connection: () -> ServerConnection? = ServerConnections::active,
    private val cachedExcluded: (ServerConnection) -> Set<String>? =
        { ServerCapabilityCache.excludedNamespaces(it.baseUrl) },
    private val fetchExcluded: suspend (ServerConnection) -> Set<String> = ::excludedNamespaces,
    private val historyRepository: HistoryRepository = ServiceRegistry.dataModule.historyRepository,
    private val profileRepository: ProfileRepository = ServiceRegistry.dataModule.profileRepository,
    private val appContext: () -> Context = { ServiceRegistry.appModule.getContext() },
) : ViewModel() {

    private var loadJob: Job? = null

    private val _state =
        MutableStateFlow<ListScreenState<ReadingStatsCalculator.ReadingStats>>(ListScreenState.Loading)

    /**
     * What the screen shows: one item, the stats, once anything was read
     * (Empty before that), or the load's error (it used to look empty).
     */
    val state: StateFlow<ListScreenState<ReadingStatsCalculator.ReadingStats>> = _state.asStateFlow()

    private fun on(event: ListScreenState.Event<ReadingStatsCalculator.ReadingStats>) {
        _state.update { ListScreenState.reduce(it, event) }
    }

    private val _tagPreference = MutableStateFlow<TagPreference?>(null)

    /** Null until loaded, and while no server is active. */
    val tagPreference: StateFlow<TagPreference?> = _tagPreference.asStateFlow()

    fun load() {
        on(ListScreenState.Event.Load)
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            try {
                val (rows, names) = withContext(Dispatchers.IO) {
                    historyRepository.getAllHistoryStatsRows() to
                        profileRepository.getAllProfiles().associate { it.id to it.name }
                }
                val stats = ReadingStatsCalculator.compute(rows, names)
                on(ListScreenState.Event.Loaded(if (stats.totalArchives == 0) emptyList() else listOf(stats)))
                loadPreference(rows, names)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load reading stats", e)
                on(ListScreenState.Event.Failed(friendlyError(appContext(), e)))
            }
        }
    }

    private suspend fun loadPreference(rows: List<HistoryStatsRow>, names: Map<Long, String>) {
        val conn = withContext(Dispatchers.IO) { connection() }
        if (conn == null) {
            _tagPreference.value = null
            return
        }
        val own = rows.filter { effectiveSourceProfileId(it.serverProfileId, conn.profileId) == conn.profileId }
        suspend fun show(excluded: Set<String>) {
            val categories = withContext(Dispatchers.IO) { TagPreferenceCalculator.compute(own, excluded) }
            _tagPreference.value = TagPreference(names[conn.profileId].orEmpty(), categories)
        }
        val cached = withContext(Dispatchers.IO) { cachedExcluded(conn) }
        show(cached.orEmpty())
        if (cached == null) {
            val fetched = fetchExcluded(conn)
            if (fetched.isNotEmpty()) show(fetched)
        }
    }

    private companion object {
        const val TAG = "ReadingStatsViewModel"
    }
}
