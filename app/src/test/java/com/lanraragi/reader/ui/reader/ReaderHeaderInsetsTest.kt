package com.lanraragi.reader.ui.reader

import android.app.Application
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updatePadding
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.widget.GalleryHeader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Edge-to-edge (enforced from targetSdk 35) lays the reader out behind the
 * status bar even when fullscreen reading is off and the bar stays up. The
 * header's clock, progress and battery sat at the top of the window, drawn
 * over the system clock and icons.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ReaderHeaderInsetsTest {

    private val insets = WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, STATUS_BAR, 0, 0))
        .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(0, CUTOUT, 0, 0))
        .build()

    private fun laidOutHeader(fullscreen: Boolean): GalleryHeader {
        val context = ContextThemeWrapper(
            ApplicationProvider.getApplicationContext<Application>(), R.style.AppTheme_Gallery
        )
        val root = LayoutInflater.from(context).inflate(R.layout.activity_gallery, null)
        val header = root.findViewById<GalleryHeader>(R.id.gallery_header)
        header.updatePadding(top = ReaderChromeController.headerTopInset(fullscreen, insets))
        header.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        header.layout(0, 0, WIDTH, header.measuredHeight)
        return header
    }

    private fun GalleryHeader.child(id: Int): View = findViewById(id)

    @Test
    fun `with the status bar up the header widgets sit below it`() {
        val header = laidOutHeader(fullscreen = false)

        for (id in listOf(R.id.clock, R.id.progress, R.id.battery)) {
            assertTrue("child $id top", header.child(id).top >= STATUS_BAR)
        }
        assertTrue(header.measuredHeight > STATUS_BAR + header.child(R.id.clock).height)
    }

    @Test
    fun `fullscreen keeps the header widgets at the top edge`() {
        val header = laidOutHeader(fullscreen = true)

        val margin = header.resources.getDimensionPixelSize(R.dimen.gallery_widget_margin_v)
        assertEquals(margin, header.child(R.id.clock).top)
        assertEquals(margin, header.child(R.id.battery).top)
    }

    private companion object {
        const val WIDTH = 1080
        const val STATUS_BAR = 136
        const val CUTOUT = 100
    }
}
