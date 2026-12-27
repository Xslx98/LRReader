package com.lanraragi.reader.ui.scene

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.archive.ArchiveTagWriter
import com.lanraragi.reader.archive.BatchTags
import com.lanraragi.reader.archive.TagChange
import com.lanraragi.reader.archive.TagOutcome
import com.lanraragi.reader.archive.TagSnapshot
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.tankoubon.TankTagWriter
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch

/** A preview is valid only for its original selection. A retry starts from a new server snapshot. */
class BatchTagViewModel : ViewModel() {
    enum class Step { CLOSED, LOADING, EDIT, PREVIEW, SAVING, REPORT }

    val step = MutableStateFlow(Step.CLOSED)
    var titles = emptyMap<String, String>()
    lateinit var snapshot: TagSnapshot
    var results = emptyMap<String, TagOutcome>()
    var from = ""
    var to = ""
    var refresh = false
    private var active = 0L
    private lateinit var batch: BatchTags
    private lateinit var change: TagChange
    private var job: Job? = null
    private var stopping = false

    fun start(profile: Long, archives: List<Archive>, tank: Boolean) {
        if (profile <= 0 || archives.isEmpty() || step.value != Step.CLOSED) return
        active = ServerSession.getActiveProfileId()
        titles = archives.associate { it.arcid to it.title }
        batch = BatchTags(if (tank) TankTagWriter else ArchiveTagWriter)
        from = ""
        to = ""
        load(profile, titles.keys.toList())
    }

    fun retry() = load(snapshot.profile, results.filterValues { it != TagOutcome.CHANGED && it != TagOutcome.UNCHANGED }.keys.toList())

    private fun load(profile: Long, ids: List<String>) {
        step.value = Step.LOADING
        job = viewModelScope.launch {
            snapshot = batch.read(profile, ids)
            step.value = if (switched()) Step.CLOSED else Step.EDIT
        }
    }

    fun preview(edit: TagChange) {
        change = edit
        step.value = Step.LOADING
        job = viewModelScope.launch {
            results = batch.preview(snapshot, edit)
            step.value = if (switched()) Step.CLOSED else Step.PREVIEW
        }
    }

    fun save() {
        if (step.value != Step.PREVIEW) return
        stopping = false
        step.value = Step.SAVING
        job = viewModelScope.launch {
            val selected = snapshot.rows.filterKeys { results[it] == TagOutcome.CHANGED }
            val saved = batch.apply(TagSnapshot(snapshot.profile, selected), change, { stopping || switched() }) { _, outcome ->
                if (outcome == TagOutcome.CHANGED) {
                    refresh = true
                    ServiceRegistry.dataModule.clearArchiveDetailCache()
                    ServiceRegistry.clientModule.tagCache.clear()
                }
            }
            results = results + saved
            step.value = if (switched()) Step.CLOSED else Step.REPORT
        }
    }

    fun switched() = active != ServerSession.getActiveProfileId()

    fun cancel() {
        if (step.value == Step.SAVING) {
            stopping = true
        } else {
            job?.cancel()
            step.value = Step.CLOSED
        }
    }
}
