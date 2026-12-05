package com.lanraragi.reader.ui.scene.gallery.list

import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.drawable.AddDeleteDrawable
import com.lanraragi.framework.drawable.DrawerArrowDrawable
import com.lanraragi.reader.widget.SearchBar
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Leaving the normal state swaps the search bar's own icon (search, or tank
 * sort) for the clear icon, so the clear icon must already be a cross: an
 * animation from "+" would flash a "+" the user never saw.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SearchBarRightIconSwapTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()
    private val clear = AddDeleteDrawable(context, Color.BLACK)
    private val helper = GalleryStateHelper(object : GalleryStateHelper.Callback {
        private val left = DrawerArrowDrawable(context, Color.BLACK)
        override fun getSearchBar() = null
        override fun getSearchBarMover() = null
        override fun getViewTransition() = null
        override fun getSearchLayout() = null
        override fun getFabLayout() = null
        override fun getSearchFab() = null
        override fun getActionFabDrawable() = null
        override fun getLeftDrawable() = left
        override fun getRightDrawable() = clear
        override fun setDrawerLockMode(mode: Int, gravity: Int) = Unit
    })

    @Test
    fun searchingShowsTheCrossAtOnce() {
        helper.onSearchBarStateChange(SearchBar.STATE_SEARCH, SearchBar.STATE_NORMAL, animation = true)

        assertEquals(1f, clear.progress)
    }
}
