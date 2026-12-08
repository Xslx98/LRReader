package com.lanraragi.reader.dao

import androidx.room.ColumnInfo

/**
 * A history row's saved intra-page scroll position: [fraction] (0.0 ~ 1.0) of
 * page [page]'s height. Either is null when never saved; [page] is also null
 * on rows saved before schema v33.
 */
data class SavedScroll(
    @ColumnInfo(name = "HISTORY_SCROLL_PAGE") val page: Int?,
    @ColumnInfo(name = "HISTORY_SCROLL_FRACTION") val fraction: Float?,
) {
    /**
     * The fraction to restore when the reader resumes on [resumePage]: the
     * saved one when it was measured on that page, or on an unknown page
     * (pre-v33 rows), else 0 (the page top). A fraction belongs to its page;
     * on another page it would land at an arbitrary height.
     */
    fun fractionOn(resumePage: Int): Float =
        if (page == null || page == resumePage) fraction ?: 0f else 0f
}
