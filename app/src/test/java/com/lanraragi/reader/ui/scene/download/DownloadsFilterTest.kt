package com.lanraragi.reader.ui.scene.download

import com.lanraragi.reader.R
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A drag rewrites the download order, so it is offered only while the list shows that order. */
class DownloadsFilterTest {

    @Test
    fun theDownloadOrderAStateFilterOrASearchKeepItReorderable() {
        assertTrue(DownloadsFilter().keepsDownloadOrder)
        assertTrue(DownloadsFilter(query = "x").keepsDownloadOrder)
        for (id in listOf(R.id.download_done, R.id.not_started, R.id.waiting, R.id.downloading, R.id.failed)) {
            assertTrue("state filter $id", DownloadsFilter(order = id).keepsDownloadOrder)
        }
        assertTrue("newest download first", DownloadsFilter(order = R.id.sort_by_create_time_desc).keepsDownloadOrder)
    }

    @Test
    fun anotherSortIsNotReorderable() {
        for (
            id in listOf(
                R.id.sort_by_name_asc, R.id.sort_by_name_desc, R.id.sort_by_rating_asc, R.id.sort_by_rating_desc,
                R.id.sort_by_file_size_asc, R.id.sort_by_file_size_desc, R.id.sort_by_gallery_id_asc,
                R.id.sort_by_gallery_id_desc, R.id.sort_by_create_time_asc,
            )
        ) {
            assertFalse("sort $id", DownloadsFilter(order = id).keepsDownloadOrder)
        }
    }
}
