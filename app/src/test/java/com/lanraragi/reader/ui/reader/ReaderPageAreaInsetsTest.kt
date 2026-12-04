package com.lanraragi.reader.ui.reader

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.widget.GalleryGuideView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * With fullscreen reading off the system bars stay up, but edge-to-edge
 * (enforced from targetSdk 35) lays the page view out behind them, so pages
 * were drawn under the status and navigation bars. The stamp overlay draws in
 * the page view's coordinates and must keep the same frame, and so must the
 * first-run guide, whose thirds show the tap zones the page view computes from
 * its own size.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReaderPageAreaInsetsTest {

    private val insets = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, STATUS_BAR, 0, 0))
        .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, NAV_BAR))
        .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(CUTOUT, 0, 0, 0))
        .build()

    /** The page view, the stamp overlay and the guide after the window insets reach them. */
    private fun pageViews(fullscreen: Boolean): List<View> {
        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Application>(), R.style.AppTheme_Gallery
        )
        val root = LayoutInflater.from(context).inflate(R.layout.activity_gallery, null)
        val pageView = root.findViewById<View>(R.id.gl_root_view)
        val stampOverlay = root.findViewById<View>(R.id.stamp_overlay)
        val guide = GalleryGuideView(context).also { root.findViewById<FrameLayout>(R.id.main).addView(it) }
        ReaderChromeController.bindPageAreaInsets(pageView, listOf(stampOverlay, guide), fullscreen)
        root.dispatchApplyWindowInsets(insets.toWindowInsets())
        return listOf(pageView, stampOverlay, guide)
    }

    private fun View.margins(): List<Int> = (layoutParams as ViewGroup.MarginLayoutParams)
        .run { listOf(leftMargin, topMargin, rightMargin, bottomMargin) }

    @Test
    fun `with the bars up the page view, the stamp overlay and the guide sit inside them`() {
        for (view in pageViews(fullscreen = false)) {
            assertEquals(listOf(CUTOUT, STATUS_BAR, 0, NAV_BAR), view.margins())
        }
    }

    @Test
    fun `fullscreen keeps the page view, the stamp overlay and the guide edge to edge`() {
        for (view in pageViews(fullscreen = true)) {
            assertEquals(listOf(0, 0, 0, 0), view.margins())
        }
    }

    private companion object {
        const val STATUS_BAR = 136
        const val NAV_BAR = 63
        const val CUTOUT = 90
    }
}
