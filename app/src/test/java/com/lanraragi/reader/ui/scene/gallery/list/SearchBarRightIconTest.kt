package com.lanraragi.reader.ui.scene.gallery.list

import com.lanraragi.reader.R
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The home search bar's right icon opens the search panel, so it shows search
 * (it was a "+", read as "add" beside the quick-search drawer's own "+");
 * tank mode's sorts.
 */
class SearchBarRightIconTest {

    @Test
    fun theGalleryListShowsSearch() {
        assertEquals(
            GalleryListChrome.RightIcon(R.drawable.v_magnify_x24, R.string.search),
            GalleryListChrome.normalRightIcon(tankMode = false),
        )
    }

    @Test
    fun tankModeShowsSort() {
        assertEquals(
            GalleryListChrome.RightIcon(R.drawable.ic_sort_filter, R.string.tank_sort),
            GalleryListChrome.normalRightIcon(tankMode = true),
        )
    }
}
