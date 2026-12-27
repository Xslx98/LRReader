package com.lanraragi.reader.ui.scene.shelf

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.ShelfBook
import com.lanraragi.reader.dao.ShelfRows
import com.lanraragi.reader.dao.ShelfState
import com.lanraragi.reader.dao.ShelfStore
import com.lanraragi.reader.dao.TankGroupReconciler
import com.lanraragi.reader.dao.rows
import com.lanraragi.reader.reading.LocalReadingProgress
import com.lanraragi.reader.reading.TankProgress
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.ui.list.SelectionModel
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class ShelfViewModel @JvmOverloads constructor(
    saved: SavedStateHandle,
    private val data: com.lanraragi.reader.module.IDataModule = ServiceRegistry.dataModule,
    private val context: android.content.Context = ServiceRegistry.appModule.getContext(),
    private val writes: com.lanraragi.reader.reading.ReadingHistoryService =
        com.lanraragi.reader.reading.ReadingHistoryService.default,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : ViewModel() {
    private val store get() = data.historyRepository.shelf
    val owner = data.profileLookupCache.activeServer.value?.id ?: 0L
    val selection = SelectionModel(saved, "shelf.$owner")
    val missing = mutableSetOf<String>()
    fun availability(id: String, gone: Boolean) {
        if (gone) missing.add(id) else missing.remove(id)
    }
    class Page(val state: ShelfState, val queue: String?, val rows: ShelfRows)
    val page = MutableStateFlow<Page?>(null)
    val failed = MutableStateFlow(false)
    var query = ""
    var local = false
    var grid = false
    var lastQueue = ShelfStore.LATER
        private set
    private var loading: Job? = null
    private var selected: String? = null
    private var initialized = false

    fun refresh() {
        if (owner <= 0) return
        loading?.cancel()
        loading = viewModelScope.launch {
            val updated = suspendRunCatching { withContext(io) { load() } }
                .onFailure { android.util.Log.e("Shelf", "Failed to load shelf", it) }.getOrNull()
            if (owner != ServerSession.getActiveProfileId()) return@launch
            failed.value = updated == null
            if (updated != null) {
                selected = updated.queue
                page.value = updated
            }
        }
    }

    private suspend fun load(): Page {
        val prefs = context.getSharedPreferences("shelf", 0)
        if (!initialized) {
            lastQueue = prefs.getString("queue.$owner", null) ?: ShelfStore.LATER
            selected = prefs.getString(owner.toString(), null)
            grid = prefs.getBoolean("grid.$owner", false)
            initialized = true
        }
        store.seed(owner) { id ->
            if (isTankoubonId(id)) TankProgress.lastRead(context, owner, id).page0
            else LocalReadingProgress.prefs(context).getInt(LocalReadingProgress.key(owner, id), -1)
        }
        val state = store.read(owner)
        val queue = selected?.takeIf(state::available) ?: selected?.let { ShelfStore.LATER }
        if (queue != null) lastQueue = queue
        check(data.profileLookupCache.findById(owner) != null)
        prefs.edit().putString(owner.toString(), queue).putBoolean("grid.$owner", grid)
            .putString("queue.$owner", lastQueue).apply()
        val rows = state.rows(queue, offline(state))
        rows.books.forEach { it.archive }
        return Page(state, queue, rows)
    }

    private suspend fun offline(state: ShelfState): Set<String> {
        val repo = data.downloadDbRepository
        val groups = repo.observeTankGroups().first().filter { it.serverProfileId == owner && it.tankId in state.books }
            .associate { it.tankId to TankGroupReconciler.decode(it.memberIdsJson) }
        val wanted = state.books.keys + groups.values.flatten()
        val ids = hashSetOf<String>()
        for (row in repo.downloadRowsForMembers(wanted)) {
            if (row.downloadState != DownloadState.FINISH) continue
            val expected = state.books[row.arcid]?.archive?.pagecount ?: 0
            if (row.serverProfileId == owner ||
                com.lanraragi.reader.download.LocalArchiveVerifier.canShare(row.arcid, row.serverProfileId, expected)
            ) ids.add(row.arcid)
        }
        for ((id, members) in groups) if (members.isNotEmpty() && ids.containsAll(members)) ids.add(id)
        return ids
    }

    fun select(queue: String?) {
        selection.exit()
        missing.clear()
        selected = queue
        refresh()
    }

    fun edit(action: suspend ShelfStore.(Long) -> Unit) {
        val profile = owner
        viewModelScope.launch {
            failed.value = false
            suspendRunCatching {
                check(profile > 0 && profile == ServerSession.getActiveProfileId())
                writes.shelfWrite { action(profile) }
            }.onSuccess {
                selection.exit()
                refresh()
            }.onFailure {
                failed.value = true
                refresh()
            }
        }
    }

    fun transfer(queue: String, id: String?, name: String?, checked: Set<String>, move: Boolean) {
        edit { into(it, id, name, queue, checked, move, emptyList()) }
    }

    fun createQueue(name: String) = edit { profile -> selected = create(profile, name) }

    private fun removeMissing(queue: String, rows: ShelfRows) {
        val flagged = rows.books.filter { it.book in missing }
        viewModelScope.launch {
            val confirmed = withContext(io) {
                flagged.filter { row ->
                    val check = suspendRunCatching { com.lanraragi.reader.reading.ShelfRoute.open(context, row, false) }
                    check.exceptionOrNull() is com.lanraragi.reader.reading.ShelfRoute.Missing
                }.mapTo(hashSetOf()) { it.book }
            }
            if (selected != queue) return@launch
            missing.retainAll(confirmed)
            if (confirmed.isNotEmpty()) edit { remove(it, queue, confirmed) } else refresh()
        }
    }

    fun clear(current: Page, action: Int) {
        val queue = current.queue ?: return
        when (action) {
            R.string.batch_delete -> edit { removeQueue(it, queue) }
            R.string.clear_all -> edit { clearQueue(it, queue) }
            R.string.queue_missing -> removeMissing(queue, current.rows)
            else -> {
                val ids = current.rows.books.filter { it.finished }.mapTo(hashSetOf()) { it.book }
                edit { remove(it, queue, ids) }
            }
        }
    }

    private var downloading: Job? = null
    private val reports = Channel<String>(Channel.BUFFERED)
    val report = reports.receiveAsFlow()
    fun download() {
        val rows = page.value?.rows ?: return
        if (downloading?.isActive == true) return
        downloading = viewModelScope.launch {
            val result = com.lanraragi.reader.download.QueueDownload(io).enqueue(context, owner, rows.books)
            reports.send(result)
            refresh()
        }
    }

    fun reorder(queue: String, rows: List<ShelfBook>) {
        val order = rows.map { it.book }
        edit { reorder(it, queue, order) }
    }
}
