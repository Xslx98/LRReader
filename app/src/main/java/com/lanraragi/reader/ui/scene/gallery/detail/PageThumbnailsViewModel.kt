/*
 * Copyright 2026 The LRReader Authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */
package com.lanraragi.reader.ui.scene.gallery.detail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.archive.ArchivePageList
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.server.OrphanProfileException
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.cover.PageThumbnailCache
import com.lanraragi.reader.cover.PreviewBook
import com.lanraragi.reader.server.probeSourceHealthy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * ViewModel for the per-page thumbnail grid shown at the bottom of
 * [GalleryDetailScene]. Owns the request lifecycle independently of
 * [GalleryDetailViewModel] — the detail-page metadata flow and the
 * thumbnail-list flow fail independently and recover independently.
 *
 * **State shape:**
 *  - [state] holds the page-count + error tier (one shot per archive
 *    enter), driven by the `/files` fetch.
 *  - [pageStates] tracks per-page request lifecycle (Loading / Failed
 *    only). A "Ready" page is denoted by *absence* from the map *plus*
 *    a bitmap present in [PageThumbnailCache]. Keeping the cache as
 *    the sole bitmap holder lets the LRU eviction actually free
 *    memory — if the map carried `Ready(bitmap)` entries the LRU
 *    eviction would be a no-op until the entire detail page exited.
 *
 * **Scene-scoped:** each detail scene owns its instance. [start] resets
 * the per-entry state itself when it is pointed at a different arcid.
 */
class PageThumbnailsViewModel(
    private val client: () -> OkHttpClient = { ServiceRegistry.networkModule.okHttpClient },
    private val exceptionHandler: CoroutineExceptionHandler = ServiceRegistry.coroutineModule.exceptionHandler,
) : ViewModel() {

    /** Top-level state of the page-thumbnail list. */
    sealed class State {
        /** Initial state before [start] runs. */
        object Idle : State()

        /** Page list is being fetched from the server. */
        object Loading : State()

        /** Page list has been retrieved; UI renders [pageCount] empty slots. */
        data class Loaded(val pageCount: Int) : State()

        /**
         * Page list fetch failed. [tier] discriminates the user-facing
         * message (unreachable server vs deleted archive vs generic).
         */
        data class Error(val tier: ErrorTier) : State()
    }

    /**
     * Differentiates the three user-visible flavours of a failed
     * `/files` fetch. Drives the localized empty-state text in the
     * Scene.
     */
    enum class ErrorTier { UNREACHABLE, DELETED, GENERIC }

    /**
     * Per-page request state. **No Bitmap field on purpose** — see the
     * class kdoc on why the cache is the sole bitmap holder.
     */
    sealed class PageState {
        /** Request is in-flight. */
        object Loading : PageState()

        /** Request finished unsuccessfully (network error, 4xx, decode failure, 202 budget exhausted). */
        object Failed : PageState()
    }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    private val _pageStates = MutableStateFlow<Map<Int, PageState>>(emptyMap())
    val pageStates: StateFlow<Map<Int, PageState>> = _pageStates.asStateFlow()

    private var currentArcid: String? = null
    private var profile = 0L
    @Volatile private var generation = 0L
    @Volatile private var book: PreviewBook? = null

    fun cached(page: Int) = book?.cached(page)
    private var initJob: Job? = null
    private val pageJobs = PageFetchJobs()

    /**
     * Begin loading the page list for [arcid]. Idempotent — calling
     * with the same arcid while [state] is [State.Loaded] is a no-op.
     *
     * **Cross-server contract:** [sourceProfileId] must be the
     * archive's *source* profile id (read from `Archive.serverProfileId`
     * which the Scene populated from the Room nav arg), **not** the
     * active profile. Without this, archives downloaded from server B
     * while active=A would route the thumbnail fetch to A and return
     * 404. Mirrors [GalleryDetailViewModel.resolveSourceServerUrl].
     */
    fun start(arcid: String, sourceProfileId: Long) {
        if (currentArcid == arcid && profile == sourceProfileId && _state.value is State.Loaded) return
        if (currentArcid == arcid && profile == sourceProfileId && _state.value is State.Loading) return

        resetForNewEntry()
        currentArcid = arcid
        profile = sourceProfileId
        val token = ++generation
        _state.value = State.Loading
        initJob = viewModelScope.launch(Dispatchers.IO + exceptionHandler) {
            var url: String? = null
            try {
                val connection = com.lanraragi.reader.util.suspendRunCatching { ServerConnections.forProfile(sourceProfileId) }
                url = connection.getOrNull()?.baseUrl
                val loaded = PreviewBook.local(sourceProfileId, url.orEmpty(), arcid) ?: run {
                    val conn = connection.getOrThrow()
                    val pages = ArchivePageList.load(conn, arcid)
                    PreviewBook(sourceProfileId, conn.baseUrl, arcid, pages.size, pages = pages)
                }
                if (generation == token) {
                    book = loaded
                    _state.value = State.Loaded(loaded.count)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val error = classifyError(e, url)
                if (generation == token) _state.value = error
            }
        }
    }

    /**
     * Request a single page thumbnail. Idempotent — concurrent /
     * repeated calls for the same [page] are coalesced by the
     * Repository's in-flight registry. Returns immediately; observers
     * see the result via [pageStates] + [PageThumbnailCache].
     *
     * **Must not be called from RecyclerView layout / bind / scroll
     * callbacks.** The synchronous `Loading` write below emits
     * [pageStates] on the caller's thread; on main, that inline-resumes
     * the Scene's `Main.immediate` collector straight into an adapter
     * `notifyItemChanged`, which RecyclerView forbids during layout.
     * Callers inside such frames must post first (see
     * [PrefetchScrollListener]).
     */
    fun requestPage(page: Int) {
        val target = book ?: return
        val loaded = _state.value as? State.Loaded ?: return
        if (page < 0 || page >= loaded.pageCount) return

        // Already in-flight or already failed — do not re-issue.
        // Cache-hit (Ready) is implicit via the absence-from-map convention.
        val cur = _pageStates.value[page]
        if (cur is PageState.Loading || cur is PageState.Failed) return
        if (cached(page) != null) return

        _pageStates.update { it + (page to PageState.Loading) }
        val job = viewModelScope.launch(
            Dispatchers.IO + exceptionHandler,
            start = CoroutineStart.LAZY,
        ) {
            val result = target.fetch(page)
            // Race-guard: drop the result if a navigation reset the VM.
            if (target !== book) return@launch
            _pageStates.update { current ->
                if (result.isSuccess) {
                    current - page  // success ⇒ remove from map; cache holds the bitmap
                } else {
                    current + (page to PageState.Failed)
                }
            }
        }
        pageJobs.track(page, job)
        job.start()
    }

    /**
     * Cancel the requests of pages outside [window] (the visible range plus
     * the prefetch rows) and return them to idle, so a fling does not leave
     * every page it passed queued ahead of the pages now on screen. They are
     * requested again when scrolled back into view. Same threading contract
     * as [requestPage].
     */
    fun retainWindow(window: IntRange) {
        val cancelled = pageJobs.cancelOutside(window)
        if (cancelled.isNotEmpty()) {
            _pageStates.update { current -> current.filterNot { (p, s) -> p in cancelled && s is PageState.Loading } }
        }
    }

    /**
     * Manually retry a [PageState.Failed] page. Clears the Failed
     * status and reissues the request. Called from the Scene when the
     * user taps a failed thumbnail.
     */
    fun retryPage(page: Int) {
        if (_pageStates.value[page] !is PageState.Failed) return
        _pageStates.update { it - page }
        requestPage(page)
    }

    /**
     * Clear all per-entry state before [start] loads a different arcid. The
     * bitmap cache is **not** invalidated here — keeping it warm lets a
     * back→forward navigation reuse work.
     */
    private fun resetForNewEntry() {
        initJob?.cancel()
        initJob = null
        pageJobs.cancelAll()
        currentArcid = null
        book = null
        _state.value = State.Idle
        _pageStates.value = emptyMap()
    }

    private suspend fun classifyError(e: Exception, baseUrl: String?): State.Error {
        if (e is OrphanProfileException) {
            return State.Error(ErrorTier.UNREACHABLE)
        }
        if (e is LRRHttpException && (e.code == HTTP_BAD_REQUEST || e.code == HTTP_NOT_FOUND)) {
            val healthy = baseUrl?.takeIf { it.isNotEmpty() }
                ?.let { probeSourceHealthy(client(), it) }
                ?: false
            return if (healthy) State.Error(ErrorTier.DELETED)
            else State.Error(ErrorTier.UNREACHABLE)
        }
        if (e is IOException) {
            return State.Error(ErrorTier.UNREACHABLE)
        }
        return State.Error(ErrorTier.GENERIC)
    }

    private companion object {
        const val HTTP_BAD_REQUEST = 400
        const val HTTP_NOT_FOUND = 404
    }
}
