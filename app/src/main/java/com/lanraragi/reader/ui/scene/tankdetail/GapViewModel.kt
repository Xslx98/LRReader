package com.lanraragi.reader.ui.scene.tankdetail

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.tankoubon.GapSearch
import com.lanraragi.reader.tankoubon.TankGaps
import com.lanraragi.reader.tankoubon.TankRepository
import com.lanraragi.reader.ui.scene.tankdetail.TankDetailViewModel.TankDetailState
import com.lanraragi.reader.ui.list.SelectionModel
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class GapViewModel(private val dispatcher: CoroutineDispatcher = Dispatchers.IO) : ViewModel() {
    enum class Step { CLOSED, LOADING, REPORT, SELECT, ERROR, ADDING, DONE }
    val step = MutableStateFlow(Step.CLOSED)
    lateinit var tank: TankDetailState
    lateinit var report: TankGaps.Report
    lateinit var gap: TankGaps.Gap
    var choices = emptyList<Pair<Archive, String>>()
    val selected = SelectionModel()
    var failures = emptyList<Archive>()
    private var job: Job? = null
    private lateinit var service: GapSearch
    private lateinit var source: ServerConnection

    fun open(state: TankDetailState, repository: TankRepository) {
        if (step.value != Step.CLOSED) return
        tank = state
        service = GapSearch(read = { conn, id -> repository.detail(conn, id).first })
        step.value = Step.LOADING
        job = viewModelScope.launch {
            report = withContext(dispatcher) { TankGaps.analyze(state.members.map { it.title }) }
            step.value = Step.REPORT
        }
    }

    fun search(target: TankGaps.Gap) {
        gap = target
        selected.exit()
        step.value = Step.LOADING
        job = viewModelScope.launch {
            val result = suspendRunCatching {
                withContext(dispatcher) {
                    val conn = ServerConnections.forProfile(tank.profileId)
                    check(conn.baseUrl == tank.baseUrl)
                    source = conn.copy(client = conn.client.newBuilder().cache(null).build())
                    service.search(source, tank.tankId, gap, tank.members)
                }
            }
            choices = result.getOrDefault(emptyList())
            step.value = if (result.isSuccess) Step.SELECT else Step.ERROR
        }
    }

    fun add() {
        if (step.value != Step.SELECT || !selected.isActive) return
        step.value = Step.ADDING
        val items = choices.map { it.first }.filter { selected.isSelected(it.arcid) }
        val saving = service.confirm(source, tank.tankId, items)
        job = viewModelScope.launch {
            failures = saving.await()
            step.value = Step.DONE
        }
    }

    fun close() {
        if (step.value == Step.ADDING) return
        job?.cancel()
        step.value = Step.CLOSED
    }
}
