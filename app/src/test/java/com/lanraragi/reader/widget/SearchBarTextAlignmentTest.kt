package com.lanraragi.reader.widget

import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The collapsed title and the edit field swap in place when the bar is
 * tapped; they must share text size and vertical paddings so the query
 * keeps its position, and the paddings must centre the text optically.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SearchBarTextAlignmentTest {

    @Before
    fun initSettings() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun titleAndEditFieldShareTypeAndPaddings() {
        val bar = SearchBar(
            ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme_Main)
        )
        val title = bar.findViewById<TextView>(R.id.search_title)
        val edit = bar.findViewById<TextView>(R.id.search_edit_text)

        assertEquals(edit.textSize, title.textSize, 0f)
        assertEquals(edit.paddingTop, title.paddingTop)
        assertEquals(edit.paddingBottom, title.paddingBottom)
        assertEquals(false, title.includeFontPadding)
        assertEquals(false, edit.includeFontPadding)
    }

    @Test
    fun lowercaseHeavyFontMovesTextUp() {
        // Roboto at 16sp on a 2.625x screen: the line box puts the baseline
        // 14.4px below the centre, the optical target is 13.0px.
        assertEquals(0 to 3, OpticalTextCentering.paddings(-38.98f, 10.25f, OpticalTextCentering.opticalCenter(29.86f, 22.18f)))
    }

    @Test
    fun fontWithDeepDescentMovesTextDown() {
        assertEquals(10 to 0, OpticalTextCentering.paddings(-30f, 14f, 13f))
    }

    @Test
    fun alreadyCentredFontNeedsNoPadding() {
        assertEquals(0 to 0, OpticalTextCentering.paddings(-36f, 10f, 13f))
    }
}
