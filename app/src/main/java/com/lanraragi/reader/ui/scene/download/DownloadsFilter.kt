package com.lanraragi.reader.ui.scene.download

import com.lanraragi.reader.R

/**
 * The Downloads list's search and filter, one value owned by
 * [DownloadsViewModel] (it replaces the searching / searchKey /
 * filterLoading flags and the filter-done event).
 *
 * @property query the search, applied to every list the label publishes;
 *   null shows the whole label
 * @property order the state filter or sort picked from the menu (its menu
 *   item id), applied after the search to every list the label publishes;
 *   null keeps the label's own order
 * @property applying a pass the user started runs (the list spins and
 *   switching label waits for it)
 */
data class DownloadsFilter(
    val query: String? = null,
    val order: Int? = null,
    val applying: Boolean = false,
) {
    /**
     * The list shows rows newest download first, the order a drag rewrites
     * (it rotates DOWNLOAD_TIME over the rows it spans). A search or a state
     * filter only hides rows; a sort by name, rating, size or id shows
     * another order, where a drag would scramble the download order unseen
     * and the row would jump back.
     */
    val keepsDownloadOrder: Boolean
        get() = order == null || order in DOWNLOAD_ORDERED

    private companion object {
        val DOWNLOAD_ORDERED = setOf(
            R.id.download_done, R.id.not_started, R.id.waiting, R.id.downloading, R.id.failed,
            R.id.sort_by_create_time_desc,
        )
    }
}
