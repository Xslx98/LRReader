package com.lanraragi.reader.ui.scene.stats

import android.content.Context
import android.os.Parcelable
import android.util.Log
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.friendlyError
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.stats.LibraryStatsSource
import com.lanraragi.reader.stats.TagCategory
import com.lanraragi.reader.stats.TagCoverage
import com.lanraragi.reader.ui.list.ListScreenState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Why the library page has nothing to analyse. */
enum class LibraryGap { NO_SERVER, NO_ARCHIVES, NO_TAGS }

/** What the library page shows: one [LibraryPage], the [gap] when empty, or the load's error. */
data class LibraryState(
    val page: ListScreenState<LibraryPage> = ListScreenState.Loading,
    val gap: LibraryGap? = null,
    /** The user asked for the reload that runs. */
    val refreshing: Boolean = false,
)

/**
 * The active server's tags by category (docs/plan-library-stats-2026-12.md).
 * The category and the filter are saved with the screen, so coming back from
 * a search finds the list as it was left; another server starts over.
 */
class LibraryStatsViewModel @JvmOverloads constructor(
    // First, so the ViewModel factory finds the (SavedStateHandle) constructor.
    private val saved: SavedStateHandle,
    private val source: LibraryStatsSource = LibraryStatsSource(),
    private val connection: () -> ServerConnection? = ServerConnections::active,
    private val serverVersion: () -> Long = { ServerSession.serverConfigVersion },
    private val background: CoroutineDispatcher = Dispatchers.Default,
    private val appContext: () -> Context = { ServiceRegistry.appModule.getContext() },
) : ViewModel() {

    private class Library(val categories: List<TagCategory>, val coverage: TagCoverage?)

    private var library: Library? = null
    private var loadedAt = 0L
    private var shownVersion: Long? = null
    private var translate: ((String, String) -> String)? = null

    /** The loaded tags with their texts, until either changes. */
    private var labelled: List<LabelledCategory>? = null

    /** Where the list left the Overview; here because the view goes when a tag is searched. */
    var overviewScroll: Parcelable? = null

    private var loadJob: Job? = null
    private var rowsJob: Job? = null

    private val _state = MutableStateFlow(LibraryState())
    val state: StateFlow<LibraryState> = _state.asStateFlow()

    private val _errors = Channel<String>(Channel.BUFFERED)

    /** Messages of refreshes that failed while the page kept what it showed. */
    val errors: Flow<String> = _errors.receiveAsFlow()

    private var selected: String?
        get() = saved[KEY_CATEGORY]
        set(value) = saved.set(KEY_CATEGORY, value)

    var filter: String
        get() = saved[KEY_FILTER] ?: ""
        private set(value) = saved.set(KEY_FILTER, value)

    /** Whether back has a filter to clear or a category to leave. */
    val canStepBack: Boolean
        get() = _state.value.page.items.isNotEmpty() && (filter.isNotEmpty() || selected != null)

    /**
     * The page is on screen (again): loads when it never did, when the server
     * changed or the tags are old; otherwise only rewrites the rows, since
     * the settings they depend on may have changed. [translate] turns a
     * namespace and a value into the text to show, or is null with tag
     * translations off.
     */
    fun onShown(translate: ((String, String) -> String)?) {
        this.translate = translate
        labelled = null
        val version = serverVersion()
        val changed = shownVersion != null && shownVersion != version
        shownVersion = version
        if (changed) {
            library = null
            selected = null
            filter = ""
            overviewScroll = null
            rowsJob?.cancel()
            _state.value = LibraryState()
        }
        if (library != null) rebuild()
        val loading = loadJob?.isActive == true
        val stale = library == null || System.currentTimeMillis() - loadedAt > STALE_MS
        if (changed || (stale && !loading)) load(force = false)
    }

    /** Asks the server again, past the cache. */
    fun refresh() = load(force = true)

    fun select(namespace: String?) {
        selected = namespace
        rebuild()
    }

    fun filterBy(text: String) {
        if (text == filter) return
        filter = text
        rebuild(FILTER_DEBOUNCE_MS)
    }

    /** Clears the filter, or leaves the category for the Overview. */
    fun stepBack() {
        if (filter.isNotEmpty()) filter = "" else selected = null
        rebuild()
    }

    private fun load(force: Boolean) {
        loadJob?.cancel()
        _state.update { LibraryState(ListScreenState.reduce(it.page, ListScreenState.Event.Load), refreshing = force) }
        loadJob = viewModelScope.launch {
            try {
                val conn = withContext(background) { connection() }
                if (conn == null || conn.baseUrl.isEmpty()) {
                    library = null
                    _state.value = LibraryState(ListScreenState.Empty, LibraryGap.NO_SERVER)
                } else {
                    load(conn, force)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load library tags", e)
                fail(friendlyError(appContext(), e))
            }
            _state.update { it.copy(refreshing = false) }
        }
    }

    private suspend fun load(conn: ServerConnection, force: Boolean) = coroutineScope {
        val coverage = async { source.coverage(conn) }
        val categories = withContext(background) { source.tags(conn, force) }
        // The tags do not wait for the line above them.
        if (categories.isNotEmpty()) show(Library(categories, library?.coverage))
        show(Library(categories, coverage.await() ?: library?.coverage))
        loadedAt = System.currentTimeMillis()
    }

    private fun show(loaded: Library) {
        if (loaded.categories !== library?.categories) labelled = null
        library = loaded
        if (loaded.categories.isEmpty()) {
            rowsJob?.cancel()
            val gap = if (loaded.coverage?.total == 0) LibraryGap.NO_ARCHIVES else LibraryGap.NO_TAGS
            _state.value = LibraryState(ListScreenState.Empty, gap)
        } else {
            rebuild()
        }
    }

    private fun fail(message: String) {
        if (library?.categories.isNullOrEmpty()) {
            _state.value = LibraryState(ListScreenState.Error(message, emptyList()))
        } else {
            _errors.trySend(message)
        }
    }

    /** Writes the rows again from what is loaded, off the main thread (thousands of tags). */
    private fun rebuild(delayMs: Long = 0L) {
        val shown = library?.takeIf { it.categories.isNotEmpty() } ?: return
        val translator = translate
        val category = selected
        val words = filter
        rowsJob?.cancel()
        rowsJob = viewModelScope.launch {
            delay(delayMs)
            val tags = labelled ?: withContext(background) {
                LibraryRows.label(shown.categories) { tag ->
                    translator?.invoke(tag.namespace, tag.value) ?: tag.value
                }
            }.also { labelled = it }
            val page = withContext(background) {
                LibraryRows.page(tags, category, words, shown.coverage, AppearanceSettings.getHideCompleted())
            }
            // A reload can have emptied the category: the Overview stands in for it.
            if (page.selected == null) selected = null
            _state.update { it.copy(page = ListScreenState.Content(listOf(page)), gap = null) }
        }
    }

    private companion object {
        const val TAG = "LibraryStatsViewModel"
        const val KEY_CATEGORY = "library_stats_category"
        const val KEY_FILTER = "library_stats_filter"
        const val FILTER_DEBOUNCE_MS = 150L

        /** As long as the tag cache keeps its tags. */
        const val STALE_MS = 10 * 60 * 1000L
    }
}
