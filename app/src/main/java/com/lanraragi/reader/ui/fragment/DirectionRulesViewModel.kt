package com.lanraragi.reader.ui.fragment

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.DirectionRule
import com.lanraragi.reader.domain.Category
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

internal class DirectionRulesViewModel : ViewModel() {
    class Screen(
        val owner: ServerConnection?,
        val rows: List<DirectionRule> = emptyList(),
        val busy: Boolean = false,
        val picker: List<Category>? = null,
        val error: Int? = null,
    )

    private val io get() = ServiceRegistry.coroutineModule.ioDispatcher
    private val data get() = ServiceRegistry.dataModule
    private val index get() = requireNotNull(data.readingDirections).rules
    val state = MutableStateFlow(Screen(null))
    private var refresh: Job? = null

    init {
        viewModelScope.launch {
            data.profileLookupCache.activeServer.collectLatest { profile ->
                refresh?.cancel()
                state.value = Screen(null)
                if (profile != null) {
                    state.value = kotlinx.coroutines.withContext(io) {
                        suspendRunCatching {
                            val owner = ServerConnections.forProfile(profile.id).copy(baseUrl = profile.url)
                            Screen(owner, index.list(profile.id))
                        }.getOrElse { Screen(null, error = R.string.download_state_failed) }
                    }
                }
            }
        }
    }

    fun label(owner: Long, row: DirectionRule) = index.name(owner, row.label) ?: row.label
    fun size(owner: Long, row: DirectionRule) = index.size(owner, row.label)

    fun consumed() {
        val last = state.value
        state.value = Screen(last.owner, last.rows)
    }

    fun sync(select: Boolean) {
        if (state.value.busy) {
            refresh?.cancel()
            consumed()
        } else run(select, !select, null)
    }

    fun choose(owner: ServerConnection, category: Boolean, label: String, previous: DirectionRule?, kind: Int?) {
        if (owner == state.value.owner && !state.value.busy) run(false, category && kind != null) {
            index.edit(owner.profileId, category, label, kind, previous?.edited)
        }
    }

    private fun run(select: Boolean, sync: Boolean, edit: (suspend () -> Unit)?) {
        val owner = state.value.owner ?: return
        val old = state.value.rows
        state.value = Screen(owner, old, busy = true)
        refresh = viewModelScope.launch(io) {
            var error = R.string.direction_invalid
            suspendRunCatching {
                check(owner == ServerConnections.active())
                edit?.invoke()
                error = R.string.download_state_failed
                val items = if (select || sync) index.refresh(owner, sync) else null
                val rows = index.list(owner.profileId)
                if (state.value.owner == owner) state.value = Screen(owner, rows, picker = items?.takeIf { select })
            }.onFailure {
                val rows = suspendRunCatching { index.list(owner.profileId) }.getOrDefault(old)
                if (state.value.owner == owner) state.value = Screen(owner, rows, error = error)
            }
        }
    }
}
