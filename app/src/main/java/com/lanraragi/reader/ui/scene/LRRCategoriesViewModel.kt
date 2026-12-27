package com.lanraragi.reader.ui.scene

import android.content.Context
import android.util.Log
import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.category.CategoryLibraryService
import com.lanraragi.reader.domain.Category
import com.lanraragi.reader.client.api.friendlyError
import com.lanraragi.reader.ui.list.ListScreenState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * ViewModel for [LRRCategoriesScene]. Manages category list state and
 * calls [CategoryLibraryService] for load/create/edit/delete.
 *
 * The Scene observes [state] for what the list shows and [uiEvent] for
 * one-shot Toast messages. View construction, adapter, dialogs, and
 * navigation remain in the Scene.
 */
class LRRCategoriesViewModel(
    /**
     * Test seam for the quick-search category-name back-fill (spec 2026-09-15,
     * Q4). The default reaches [ServiceRegistry] lazily, at call time, so the
     * no-arg construction the Scene's ViewModelProvider uses never touches the
     * registry — and tests that don't care (no data module installed) still
     * construct the VM without pinning this parameter.
     */
    private val categoryNameSync: suspend (List<Category>) -> Unit = { categories ->
        ServiceRegistry.dataModule.quickSearchRepository.syncCategoryNames(categories.map { it.id to it.name })
    },
    private val library: CategoryLibraryService = CategoryLibraryService.default,
    private val appContext: () -> Context = { ServiceRegistry.appModule.getContext() },
) : ViewModel() {

    // -------------------------------------------------------------------------
    // Screen state
    // -------------------------------------------------------------------------

    private val _state = MutableStateFlow<ListScreenState<Category>>(ListScreenState.Loading)

    /**
     * What the screen shows: the sorted categories (pinned first, then by
     * name), or loading / empty / the last load's error. Survives rotation.
     */
    val state: StateFlow<ListScreenState<Category>> = _state.asStateFlow()

    private fun on(event: ListScreenState.Event<Category>) {
        _state.update { ListScreenState.reduce(it, event) }
    }

    // -------------------------------------------------------------------------
    // One-shot UI events
    // -------------------------------------------------------------------------

    // Buffered channel: an event sent while the view is stopped or gone
    // waits for the next collector (see ServerListViewModel._uiEvent).
    private val _uiEvent = Channel<CategoriesUiEvent>(Channel.BUFFERED)

    /** One-shot events for Toast display (success/error messages). */
    val uiEvent: Flow<CategoriesUiEvent> = _uiEvent.receiveAsFlow()

    /**
     * Sealed interface for one-shot UI events emitted by this ViewModel.
     * The Scene observes [uiEvent] and dispatches via `when`.
     */
    sealed interface CategoriesUiEvent {
        /** A failure the screen does not show by itself (a write, or a reload while categories are shown). */
        data class ShowError(val message: String) : CategoriesUiEvent
        data class ShowSuccess(val messageResId: Int) : CategoriesUiEvent
    }

    // -------------------------------------------------------------------------
    // API operations
    // -------------------------------------------------------------------------

    /**
     * Fetches all categories from LANraragi, sorts them (pinned first), and
     * publishes them as the [state]; a failure becomes the state's error
     * (shown as an error view, or as a toast while categories are shown).
     */
    fun loadCategories() {
        on(ListScreenState.Event.Load)
        viewModelScope.launch(Dispatchers.IO) { reload() }
    }

    /**
     * Creates a new category on the server, then reloads the list.
     */
    fun createCategory(name: String, search: String?, pinned: Boolean) =
        writeThenReload(R.string.lrr_category_created) { library.create(name, search, pinned) }

    class Draft(
        val target: com.lanraragi.reader.server.ServerConnection, val server: String,
        var name: String, var filter: String, var pinned: Boolean = false,
    )

    val editing = MutableStateFlow<Draft?>(null)
    private var submitting = false

    fun offer(name: String, filter: String?, sortBy: String? = null) {
        val server = com.lanraragi.reader.server.ServerSession.activeServer() ?: return
        val target = com.lanraragi.reader.server.ServerConnections.active() ?: return
        if (!submitting && target.profileId == server.id && target.baseUrl == server.url) {
            val expression = com.lanraragi.reader.archive.LastReadSearch.expression(target.baseUrl, filter, sortBy)
            editing.value = Draft(target, server.name, name, expression.orEmpty().trim())
        }
    }

    fun submit(draft: Draft) {
        if (submitting || editing.value !== draft) return
        editing.value = null
        submitting = true
        viewModelScope.launch {
            try {
                if (!library.createDynamic(draft.target, draft.name.trim(), draft.filter.trim(), draft.pinned)) {
                    _uiEvent.trySend(CategoriesUiEvent.ShowError(appContext().getString(R.string.dynamic_changed)))
                } else if (draft.target.profileId == com.lanraragi.reader.server.ServerSession.getActiveProfileId()) {
                    _uiEvent.trySend(CategoriesUiEvent.ShowSuccess(R.string.lrr_category_created))
                    reload()
                }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                if (draft.target.profileId == com.lanraragi.reader.server.ServerSession.getActiveProfileId()) {
                    editing.value = draft
                    emitError(e)
                }
            } finally {
                submitting = false
            }
        }
    }

    /**
     * Updates an existing category on the server, then reloads the list.
     */
    fun editCategory(categoryId: String, name: String, search: String?, pinned: Boolean) =
        writeThenReload(R.string.lrr_category_updated) { library.update(categoryId, name, search, pinned) }

    /**
     * Deletes a category from the server, then reloads the list.
     */
    fun deleteCategory(categoryId: String) =
        writeThenReload(R.string.lrr_category_deleted) { library.delete(categoryId) }

    // -------------------------------------------------------------------------
    // Internal helpers
    // -------------------------------------------------------------------------

    /**
     * Runs [write] (which the service finishes even if this screen closes),
     * then reports [successRes] and reloads. Nothing happens when no server is
     * configured; a failure is reported as [CategoriesUiEvent.ShowError].
     */
    private fun writeThenReload(@StringRes successRes: Int, write: suspend () -> Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                if (!write()) return@launch
                _uiEvent.trySend(CategoriesUiEvent.ShowSuccess(successRes))
                reload()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                emitError(e)
            }
        }
    }

    /**
     * Loads the categories into the [state]. No server configured (null)
     * answers an empty list, so the screen does not spin forever. A failure
     * while categories are shown keeps them and is reported as a toast.
     */
    private suspend fun reload() {
        try {
            val categories = library.load().orEmpty()
            on(ListScreenState.Event.Loaded(ArrayList(categories)))
            syncNames(categories)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            Log.e(TAG, "Failed to load categories", e)
            val message = friendlyError(appContext(), e)
            on(ListScreenState.Event.Failed(message))
            if (_state.value.items.isNotEmpty()) _uiEvent.trySend(CategoriesUiEvent.ShowError(message))
        }
    }

    private fun emitError(e: Exception) {
        _uiEvent.trySend(CategoriesUiEvent.ShowError(friendlyError(appContext(), e)))
    }

    /**
     * Back-fill / refresh quick-search category names from a freshly loaded
     * list. Display-only data: a failure must never surface as a categories
     * error, so it is logged and swallowed (cancellation still propagates).
     */
    private suspend fun syncNames(categories: List<Category>) {
        try {
            categoryNameSync(categories)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Literal message only: a template with property access would defeat the R8 Log strip.
            Log.w(TAG, "Quick-search category name sync failed")
        }
    }

    companion object {
        private const val TAG = "LRRCategoriesViewModel"
    }
}
