package com.lanraragi.reader.widget

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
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
 * bar in the theme's colour (it was colorPrimary/toolbarColor everywhere,
 * a bright teal band in Dark and Black).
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
        for (theme in listOf(R.style.AppTheme_Settings, R.style.AppTheme_Settings_Dark, R.style.AppTheme_Settings_Black)) {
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
            val lightButtons = WindowCompat.getInsetsController(activity.window, root).isAppearanceLightNavigationBars
            assertEquals(name, theme == R.style.AppTheme_Settings, lightButtons)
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

    @Test
    fun lightSettingsActionBarHasALightTitle() {
        val settings = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme_Settings)
        val value = android.util.TypedValue()
        assertTrue(settings.theme.resolveAttribute(androidx.appcompat.R.attr.actionBarTheme, value, true))
        val actionBar = ContextThemeWrapper(settings, value.resourceId)
        val title = actionBar.attrColor(android.R.attr.textColorPrimary)
        assertTrue("title ${Integer.toHexString(title)} is not light", Color.luminance(title) > 0.9f)
    }
}
