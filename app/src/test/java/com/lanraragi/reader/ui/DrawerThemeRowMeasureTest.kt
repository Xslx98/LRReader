package com.lanraragi.reader.ui

import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The drawer measures its children at the whole panel width first, then at
 * the menu's width. Text that only wraps at the second width must still get
 * its full height, or the theme row clips it (long captions, large fonts).
 * Native graphics: the legacy text measure never wraps.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DrawerThemeRowMeasureTest {

    @Test
    fun theRowGrowsWhenItsTextWrapsInTheDrawerWidth() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = controller.get()
        activity.setTheme(R.style.AppTheme_Main)
        controller.create()
        activity.setContentView(R.layout.activity_main)
        val row = activity.findViewById<View>(R.id.theme_switch)
        DrawerThemeRow(row, onSummaryClicked = {}) { _, _ -> }.bind()
        val caption = row.findViewById<TextView>(R.id.theme_caption)
        val name = row.findViewById<TextView>(R.id.theme_name)
        // Wraps in the menu's width, fits on one line in the whole panel.
        caption.text = "Theme theme theme theme"
        name.text = row.context.getString(R.string.settings_eh_theme_light)

        val drawer = row.parent.parent as View
        val density = row.resources.displayMetrics.density
        // DrawerLayout measures the drawer at most this wide; the menu sets the width.
        drawer.measure(
            View.MeasureSpec.makeMeasureSpec((1000 * density).toInt(), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec((2000 * density).toInt(), View.MeasureSpec.EXACTLY),
        )

        assertTrue("the caption wraps at the drawer width", caption.lineCount > 1)
        for (text in listOf(caption, name)) {
            val full = text.layout.getLineTop(text.lineCount) + text.paddingTop + text.paddingBottom
            assertTrue("${text.text}: ${text.measuredHeight} < $full, squeezed", text.measuredHeight >= full)
        }
    }
}
