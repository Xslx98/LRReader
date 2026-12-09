package com.lanraragi.reader.widget

import android.graphics.Paint
import android.graphics.drawable.ColorDrawable
import android.view.ContextThemeWrapper
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The collapsed title and the edit field swap in place when the bar is
 * tapped; they must share text size and vertical paddings so the query
 * keeps its position, and the paddings must centre the text optically.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE) // real Paint font metrics for the span test
class SearchBarTextAlignmentTest {

    @Before
    fun initSettings() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
    }

    private fun newBar() = SearchBar(
        ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme_Main)
    )

    @Test
    fun titleAndEditFieldShareTypeAndPaddings() {
        val bar = newBar()
        val title = bar.findViewById<TextView>(R.id.search_title)
        val edit = bar.findViewById<TextView>(R.id.search_edit_text)

        assertEquals(edit.textSize, title.textSize, 0f)
        assertEquals(edit.paddingTop, title.paddingTop)
        assertEquals(edit.paddingBottom, title.paddingBottom)
        assertEquals(false, title.includeFontPadding)
        assertEquals(false, edit.includeFontPadding)
    }

    @Test
    fun aPromptTitleTakesTheHintColour_untilARealTitleIsSet() {
        val bar = newBar()
        val title = bar.findViewById<TextView>(R.id.search_title)
        val edit = bar.findViewById<TextView>(R.id.search_edit_text)
        val primary = title.currentTextColor
        assertNotEquals("hint and title colours must differ for this test", primary, edit.currentHintTextColor)

        bar.setTitleHint(R.string.download_search_hint)
        assertEquals(edit.currentHintTextColor, title.currentTextColor)

        bar.setTitle("query")
        assertEquals(primary, title.currentTextColor)

        bar.setTitleHint(R.string.download_search_hint)
        bar.setSearch("query")
        assertEquals(primary, title.currentTextColor)
    }

    @Test
    fun theInlineHintIcon_leavesTheLineMetricsAlone() {
        val icon = ColorDrawable().apply { setBounds(0, 0, 40, 40) }
        val paint = Paint().apply { textSize = 32f }
        val fm = paint.fontMetricsInt
        val before = listOf(fm.top, fm.ascent, fm.descent, fm.bottom)

        val width = OpticalCenterImageSpan(icon).getSize(paint, "   ", 1, 2, fm)

        assertEquals(40, width)
        assertEquals(before, listOf(fm.top, fm.ascent, fm.descent, fm.bottom))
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
