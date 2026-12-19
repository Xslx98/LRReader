package com.lanraragi.reader.download.search

import com.lanraragi.reader.download.DownloadStorageUsage
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.download.DownloadManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.lanraragi.reader.dao.DownloadState

class DownloadListInfosExecutor {

    @Suppress("unused")
    private val TAG = "DownloadSearchingExecutor"

    private var mDownloadSearchCallback: DownloadSearchCallback? = null

    private val mList: List<DownloadInfo>?
    private var resultList: List<DownloadInfo>? = null

    @Suppress("unused")
    private var mDownloadManager: DownloadManager? = null

    constructor(mList: List<DownloadInfo>?, downloadManager: DownloadManager?) {
        this.mList = mList
        mDownloadManager = downloadManager
    }

    fun setDownloadSearchingListener(downloadSearchCallback: DownloadSearchCallback?) {
        mDownloadSearchCallback = downloadSearchCallback
    }

    fun executeFilterAndSort(id: Int) {
        ServiceRegistry.coroutineModule.ioScope.launch {
            resultList = when (id) {
                R.id.download_done -> filterDownloadState(DownloadState.FINISH)
                R.id.not_started -> filterDownloadState(DownloadState.NONE)
                R.id.waiting -> filterDownloadState(DownloadState.WAIT)
                R.id.downloading -> filterDownloadState(DownloadState.DOWNLOAD)
                R.id.failed -> filterDownloadState(DownloadState.FAILED)
                R.id.sort_by_gallery_id_asc,
                R.id.sort_by_gallery_id_desc,
                R.id.sort_by_create_time_asc,
                R.id.sort_by_create_time_desc,
                R.id.sort_by_rating_asc,
                R.id.sort_by_rating_desc,
                R.id.sort_by_name_asc,
                R.id.sort_by_name_desc,
                R.id.sort_by_file_size_asc,
                R.id.sort_by_file_size_desc -> sortByType(id)
                R.id.all, R.id.sort_by_default -> mList
                else -> mList
            }

            withContext(Dispatchers.Main) {
                resultList?.let { mDownloadSearchCallback?.onDownloadSearchSuccess(it) }
            }
        }
    }

    /**
     * The list in the order of menu item [type]. Rows with equal keys keep
     * their order in the list (the sort is stable), in both directions.
     */
    private suspend fun sortByType(type: Int): List<DownloadInfo> {
        if (mList == null) {
            return ArrayList()
        }
        // If sorting by file size, calculate all file sizes first
        if (type == R.id.sort_by_file_size_asc || type == R.id.sort_by_file_size_desc) {
            for (info in mList) {
                info.fileSize = DownloadStorageUsage.sizeOf(DownloadStorageUsage.Target.of(info))
            }
        }
        val order = ORDERS[type] ?: return mList
        return mList.sortedWith(order)
    }

    private fun filterDownloadState(state: DownloadState): List<DownloadInfo> {
        val list = ArrayList<DownloadInfo>()
        if (mList == null) {
            return list
        }
        for (info in mList) {
            if (info.state == state) {
                list.add(info)
            }
        }
        return list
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
            R.id.sort_by_file_size_asc to compareBy { it.fileSize },
            R.id.sort_by_file_size_desc to compareByDescending { it.fileSize },
        )
    }
}
