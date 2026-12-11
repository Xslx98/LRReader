package com.lanraragi.reader.widget

import android.app.Application
import android.graphics.RectF
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.PageTransform
import com.lanraragi.reader.R
import com.lanraragi.reader.domain.ReaderStamp
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A half of a split page: the transform's image rect is the whole page (stamp
 * positions stay page-relative) and its clip the half on screen, so the
 * other half's markers neither show nor take touches, and a new stamp lands
 * only on the shown half.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class StampOverlaySplitTest {

    private val events = mutableListOf<String>()
    private val view = StampOverlayView(
        ContextThemeWrapper(ApplicationProvider.getApplicationContext<Application>(), R.style.AppTheme)
    ).apply {
        // Page 4 is 2000 wide; only its left half [0, 1000] shows (the clip),
        // its right half's place is the neighbour's (a page turn in flight).
        transforms = listOf(PageTransform(4, RectF(0f, 0f, 2000f, 1000f), RectF(0f, 0f, 1000f, 1000f)))
        stampsProvider = { page ->
            if (page == 4) listOf(ReaderStamp("left", "25,50"), ReaderStamp("right", "75,50")) else emptyList()
        }
        callback = object : StampOverlayView.Callback {
            override fun onStampTapped(stamp: ReaderStamp, page0: Int, screenX: Float, screenY: Float) {
                events += "tap ${stamp.id}"
            }
            override fun onPlaceRequested(page0: Int, normX: Float, normY: Float) {
                events += "place $page0 ${"%.2f".format(normX)},${"%.2f".format(normY)}"
            }
            override fun onStampDropped(stamp: ReaderStamp, page0: Int, normX: Float, normY: Float) {
                events += "drop ${stamp.id}"
            }
        }
    }

    private fun tap(x: Float, y: Float) {
        val t = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(t, t, MotionEvent.ACTION_DOWN, x, y, 0)
        val up = MotionEvent.obtain(t, t + 10, MotionEvent.ACTION_UP, x, y, 0)
        if (view.onTouchEvent(down)) view.onTouchEvent(up)
        down.recycle()
        up.recycle()
    }

    @Test
    fun `a marker on the shown half takes a tap, one on the hidden half does not`() {
        // "left" (25 %) is at x = 500, "right" (75 %) at x = 1500, outside the clip.
        tap(1500f, 500f)
        tap(500f, 500f)
        assertEquals(listOf("tap left"), events)
    }

    @Test
    fun `a new stamp is placed on the whole page, from the shown half only`() {
        view.placing = true
        tap(1500f, 500f)
        tap(500f, 500f)
        assertEquals("percent of the whole page", listOf("place 4 25.00,50.00"), events)
    }
}
