package com.lanraragi.reader.ui.fragment

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.download.DownloadStorageUsage
import com.lanraragi.reader.download.DownloadStorageUsage.Target
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A manual recalculation survives recreation. Cancelling never schedules another walk. */
internal class DownloadUsageViewModel(
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val measure: suspend (Target, Boolean) -> Long? = DownloadStorageUsage::measure,
) : ViewModel() {
    data class State(
        val count: Int = 0,
        val usage: DownloadStorageUsage.Summary? = null,
        val refreshing: Boolean = false,
        val calculating: Boolean = false,
    )

    private var task: Job? = null
    private var measuring = emptyList<Target>()
    private var previous = State()
    private val mutable = MutableStateFlow(previous)
    val state = mutable.asStateFlow()

    fun cancel() {
        task?.cancel()
        mutable.value = previous
    }

    fun load(rows: List<Target>, force: Boolean = false) {
        if (task?.isActive == true && measuring == rows && !force) return
        val refresh = force || mutable.value.refreshing
        cancel()
        measuring = rows
        if (rows.isEmpty()) {
            previous = State(usage = DownloadStorageUsage.Summary(0, 0))
            mutable.value = previous
            return
        }
        mutable.value = State(rows.size, refreshing = refresh, calculating = true)
        task = viewModelScope.launch {
            val result = withContext(io) { DownloadStorageUsage.summary(rows) { measure(it, refresh) } }
            previous = State(rows.size, result)
            mutable.value = previous
        }
    }
}
