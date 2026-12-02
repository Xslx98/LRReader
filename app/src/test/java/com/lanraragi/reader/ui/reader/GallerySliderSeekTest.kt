package com.lanraragi.reader.ui.reader

import android.widget.SeekBar
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A slider drag lands through [GallerySliderController.onSeek], so the reader
 * treats it as a jump; the drag's start and end are reported for the return
 * button that shares the bubble's row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class GallerySliderSeekTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    @Test
    fun `a slider drag lands through onSeek and reports its tracking`() {
        val slider = GallerySliderController()
        val seeks = mutableListOf<Int>()
        val tracking = mutableListOf<Boolean>()
        slider.onSeek = { seeks += it }
        slider.onTrackingChanged = { tracking += it }
        slider.size = 100
        slider.currentIndex = 5
        val bar = SeekBar(context).apply { max = 99 }

        bar.progress = 40
        slider.onStartTrackingTouch(bar)
        slider.onStopTrackingTouch(bar)
        bar.progress = 5
        slider.onStartTrackingTouch(bar)
        slider.onStopTrackingTouch(bar)

        assertEquals("letting go on the current page is no jump", listOf(40), seeks)
        assertEquals(listOf(true, false, true, false), tracking)
        slider.removeCallbacks()
    }
}
