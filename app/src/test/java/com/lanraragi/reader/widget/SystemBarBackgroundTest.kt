package com.lanraragi.reader.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.core.graphics.ColorUtils
import androidx.core.view.WindowCompat
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import com.lanraragi.reader.ui.LicenseActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Settings and the toolbar activities paint what shows through the
 * transparent system bars: the status bar in colorPrimaryDark, the navigation
 * bar in the theme's colour (both the canvas), with dark icons on Light.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SystemBarBackgroundTest {

    private fun paint(root: FrameLayout, width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        root.background.setBounds(0, 0, width, height)
        root.background.draw(Canvas(bitmap))
        return bitmap
    }

    @Test
    fun bandsCoverTheSystemBarPaddingOnly() {
        val root = FrameLayout(ApplicationProvider.getApplicationContext())
        root.setPadding(0, 50, 30, 40)
        root.background = SystemBarBackground(root, Color.RED, Color.BLUE)
        val bitmap = paint(root, 100, 300)

        assertEquals("status bar", Color.RED, bitmap.getPixel(10, 10))
        assertEquals("content left to the content", Color.TRANSPARENT, bitmap.getPixel(10, 150))
        assertEquals("navigation bar at the bottom", Color.BLUE, bitmap.getPixel(10, 280))
        assertEquals("navigation bar on the side", Color.BLUE, bitmap.getPixel(90, 150))
        assertEquals("side navigation bar's top corner", Color.BLUE, bitmap.getPixel(90, 10))
    }

    @Test
    fun installUsesTheThemesBarColours() {
        for (theme in listOf(R.style.AppTheme_Settings, R.style.AppTheme_Settings_Dark)) {
            val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
            val activity = controller.get()
            activity.setTheme(theme)
            controller.create()
            val root = FrameLayout(activity)
            root.setPadding(0, 50, 0, 40)
            activity.setContentView(root)

            SystemBarBackground.install(activity.window, root)
            val bitmap = paint(root, 100, 300)

            val name = activity.resources.getResourceEntryName(theme)
            assertEquals(name, activity.attrColor(androidx.appcompat.R.attr.colorPrimaryDark), bitmap.getPixel(10, 10))
            assertEquals(name, activity.attrColor(android.R.attr.navigationBarColor), bitmap.getPixel(10, 280))
            val insets = WindowCompat.getInsetsController(activity.window, root)
            assertEquals(name, theme == R.style.AppTheme_Settings, insets.isAppearanceLightNavigationBars)
            assertEquals(name, theme == R.style.AppTheme_Settings, insets.isAppearanceLightStatusBars)
            controller.destroy()
        }
    }

    @Test
    fun toolbarScreensInstallIt() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
        val controller = Robolectric.buildActivity(LicenseActivity::class.java).setup()
        val root = controller.get().findViewById<android.view.View>(R.id.toolbar_root)
        assertTrue(root.background is SystemBarBackground)
        controller.destroy()
    }

    /** The Settings action bar sits on the canvas: its title follows the theme and stays readable. */
    @Test
    fun settingsActionBarTitleIsReadableOnTheCanvas() {
        for (theme in listOf(R.style.AppTheme_Settings, R.style.AppTheme_Settings_Dark)) {
            val settings = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), theme)
            // Read the title through the action bar's own overlay, if the theme sets one.
            val overlay = android.util.TypedValue()
            val actionBar = if (settings.theme.resolveAttribute(androidx.appcompat.R.attr.actionBarTheme, overlay, true) &&
                overlay.resourceId != 0
            ) {
                ContextThemeWrapper(settings, overlay.resourceId)
            } else {
                settings
            }
            val title = actionBar.attrColor(android.R.attr.textColorPrimary)
            val bar = settings.attrColor(R.attr.toolbarColor)
            val ratio = ColorUtils.calculateContrast(title, bar)
            assertTrue("title %.2f:1 on the action bar".format(ratio), ratio >= 4.5)
        }
    }
}
