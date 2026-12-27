package com.lanraragi.reader.download.search

import com.lanraragi.reader.R
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.download.DownloadStorageUsage
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Processes a stable list of Room rows within the caller's job. */
internal class DownloadListInfosExecutor(
    private val ioDispatcher: CoroutineDispatcher,
    private val measure: suspend (DownloadStorageUsage.Target) -> Long? = DownloadStorageUsage::sizeOf,
) {
    suspend fun executeFilterAndSort(
        rows: List<DownloadInfo>,
        id: Int,
        members: Map<String, List<DownloadInfo>> = emptyMap(),
    ): List<DownloadInfo> = when (id) {
        R.id.download_done -> rows.filter { it.state == DownloadState.FINISH }
        R.id.not_started -> rows.filter { it.state == DownloadState.NONE }
        R.id.waiting -> rows.filter { it.state == DownloadState.WAIT }
        R.id.downloading -> rows.filter { it.state == DownloadState.DOWNLOAD }
        R.id.failed -> rows.filter { it.state == DownloadState.FAILED }
        R.id.sort_by_file_size_asc, R.id.sort_by_file_size_desc -> bySize(rows, id, members)
        else -> ORDERS[id]?.let { rows.sortedWith(it) } ?: rows
    }

    private suspend fun bySize(
        rows: List<DownloadInfo>, id: Int, members: Map<String, List<DownloadInfo>>,
    ): List<DownloadInfo> {
        val sizes = withContext(ioDispatcher) {
            val keys = HashMap<DownloadInfo, Long?>(rows.size)
            for (row in rows) {
                currentCoroutineContext().ensureActive()
                keys[row] = if (row.arcid.startsWith("TANK_")) {
                    members[row.rowKey]?.takeIf { it.isNotEmpty() }?.let {
                        val sum = DownloadStorageUsage.summary(DownloadStorageUsage.snapshot(it), measure)
                        sum.bytes.takeIf { sum.unknown == 0 }
                    }
                } else measure(DownloadStorageUsage.Target.of(row))
            }
            keys
        }
        val order = compareBy<DownloadInfo> { sizes.getValue(it) }
        val knownFirst = compareBy<DownloadInfo> { sizes[it] == null }
        return rows.sortedWith(knownFirst.then(if (id == R.id.sort_by_file_size_asc) order else order.reversed()))
    }

    companion object {
        /** Rows without a title come last whichever way the names run. */
        private val untitledLast = compareBy<DownloadInfo> { it.title == null }

        private val ORDERS: Map<Int, Comparator<DownloadInfo>> = mapOf(
            R.id.sort_by_gallery_id_asc to compareBy { it.arcid.orEmpty() },
            R.id.sort_by_gallery_id_desc to compareByDescending { it.arcid.orEmpty() },
            R.id.sort_by_create_time_asc to compareBy { it.time },
            R.id.sort_by_create_time_desc to compareByDescending { it.time },
            R.id.sort_by_rating_asc to compareBy { it.rating },
            R.id.sort_by_rating_desc to compareByDescending { it.rating },
            R.id.sort_by_name_asc to untitledLast.thenBy(String.CASE_INSENSITIVE_ORDER) { it.title.orEmpty() },
            R.id.sort_by_name_desc to
                untitledLast.thenByDescending(String.CASE_INSENSITIVE_ORDER) { it.title.orEmpty() },
        )
    }
}
