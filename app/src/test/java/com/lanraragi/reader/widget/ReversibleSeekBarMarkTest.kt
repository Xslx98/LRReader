package com.lanraragi.reader.widget

import android.view.View
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The jump-origin mark on the page slider sits where the thumb would for that page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ReversibleSeekBarMarkTest {

    private val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme_Gallery)

    @Test
    fun `the slider mark sits where the thumb would for that page`() {
        val seekBar = ReversibleSeekBar(context)
        seekBar.max = 99
        seekBar.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(48, View.MeasureSpec.EXACTLY),
        )
        seekBar.layout(0, 0, 1000, 48)
        for (page in listOf(0, 40, 99)) {
            seekBar.progress = page
            val thumb = seekBar.thumb
            val thumbCentre = seekBar.paddingLeft - seekBar.thumbOffset + thumb.bounds.exactCenterX()
            val mark = ReversibleSeekBar.markCenterX(
                page, seekBar.max, seekBar.width, seekBar.paddingLeft, seekBar.paddingRight,
                thumb.intrinsicWidth, seekBar.thumbOffset,
            )
            assertEquals("page $page", thumbCentre, mark, 0.5f)
        }
    }
}
