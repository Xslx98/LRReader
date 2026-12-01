package com.lanraragi.reader.ui.reader

import android.app.Application
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.core.graphics.Insets
import androidx.core.view.DisplayCutoutCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.widget.GalleryHeader
import org.junit.Assert.assertEquals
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

    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext<Application>(), R.style.AppTheme_Gallery
    )
    private val margin = context.resources.getDimensionPixelSize(R.dimen.gallery_widget_margin_v)
    private val widgets = listOf(R.id.clock, R.id.progress, R.id.battery)

    /** A centred punch hole from the top edge down to [bottom], reporting [safeTop]. */
    private fun insets(statusBar: Int, safeTop: Int, bottom: Int): WindowInsetsCompat {
        val hole = Rect(WIDTH / 2 - 40, 0, WIDTH / 2 + 40, bottom)
        return WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, statusBar, 0, 0))
            .setInsets(WindowInsetsCompat.Type.displayCutout(), Insets.of(0, safeTop, 0, 0))
            .setDisplayCutout(DisplayCutoutCompat(Rect(0, safeTop, 0, 0), listOf(hole)))
            .build()
    }

    private fun laidOutHeader(fullscreen: Boolean, insets: WindowInsetsCompat): GalleryHeader {
        val root = LayoutInflater.from(context).inflate(R.layout.activity_gallery, null)
        val header = root.findViewById<GalleryHeader>(R.id.gallery_header)
        ReaderChromeController.bindHeaderInsets(header, fullscreen)
        header.dispatchApplyWindowInsets(insets.toWindowInsets())
        header.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        header.layout(0, 0, WIDTH, header.measuredHeight)
        return header
    }

    private fun GalleryHeader.topOf(id: Int): Int = findViewById<View>(id).top

    @Test
    fun `with the status bar up the header widgets sit below it`() {
        val header = laidOutHeader(fullscreen = false, insets(statusBar = 136, safeTop = 100, bottom = 100))

        for (id in widgets) assertEquals("widget $id", 136 + margin, header.topOf(id))
    }

    @Test
    fun `a cutout deeper than the status bar pushes the widgets below the cutout`() {
        val header = laidOutHeader(fullscreen = false, insets(statusBar = 100, safeTop = 150, bottom = 150))

        for (id in widgets) assertEquals("widget $id", 150 + margin, header.topOf(id))
    }

    @Test
    fun `a notch reaching past the inset moves the progress just below it`() {
        val header = laidOutHeader(fullscreen = false, insets(statusBar = 136, safeTop = 100, bottom = 200))

        assertEquals(200 + margin, header.topOf(R.id.progress))
        assertEquals(136 + margin, header.topOf(R.id.clock))
    }

    @Test
    fun `fullscreen keeps the header at the top edge and steps the progress past the notch`() {
        val header = laidOutHeader(fullscreen = true, insets(statusBar = 136, safeTop = 100, bottom = 100))

        assertEquals(margin, header.topOf(R.id.clock))
        assertEquals(margin, header.topOf(R.id.battery))
        assertEquals(100 + margin, header.topOf(R.id.progress))
    }

    private companion object {
        const val WIDTH = 1080
    }
}
