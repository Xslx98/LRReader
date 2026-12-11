package com.lanraragi.reader.ui.reader

import android.app.Application
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.reader.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The top bar's page label: one page, a spread, or a half of a split page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReaderTopBarPageTest {

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val root = FrameLayout(context).apply {
        for (id in listOf(R.id.reader_top_bar_title, R.id.reader_top_bar_subtitle)) {
            addView(TextView(context).also { it.id = id })
        }
        for (id in listOf(
            R.id.reader_top_bar_shift, R.id.reader_top_bar_back, R.id.reader_top_bar_settings,
            R.id.reader_top_bar_direction, R.id.reader_top_bar_rotation,
        )) {
            addView(View(context).also { it.id = id })
        }
    }
    private val bar = ReaderTopBar(root, object : ReaderTopBar.Callback {
        override fun onTopBarBack() = Unit
        override fun onTopBarSettings() = Unit
        override fun onTopBarSettingChanged() = Unit
        override fun onTopBarPopup(open: Boolean) = Unit
        override fun onTopBarShiftPairing() = Unit
    }) { null }
    private val subtitle: String get() = root.findViewById<TextView>(R.id.reader_top_bar_subtitle).text.toString()

    @Test
    fun `a half of a split page follows the page number`() {
        bar.setPage(104, 104, 200)
        assertEquals("Page 105 / 200", subtitle)
        bar.setPage(104, 104, 200, GalleryView.HALF_FIRST)
        assertEquals("Page 105 / 200 · 1/2", subtitle)
        bar.setPage(104, 104, 200, GalleryView.HALF_SECOND)
        assertEquals("Page 105 / 200 · 2/2", subtitle)
        bar.setPage(104, 105, 200)
        assertEquals("Page 105-106 / 200", subtitle)
    }
}
