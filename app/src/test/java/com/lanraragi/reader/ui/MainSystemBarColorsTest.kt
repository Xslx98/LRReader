package com.lanraragi.reader.ui

import android.app.Activity
import androidx.annotation.ColorRes
import androidx.annotation.StyleRes
import androidx.core.view.WindowCompat
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R
import com.lanraragi.reader.widget.AppDrawerLayout
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The strip MainActivity's drawer layout paints under the navigation bar
 * was DrawerLayout's default black in every theme (audit 2026-11-30 P1-14):
 * it takes the theme's navigation bar colour (the canvas), with dark status
 * and navigation icons on a light theme so they stay readable when the
 * system is in night mode.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class MainSystemBarColorsTest {

    private fun applyIn(@StyleRes theme: Int, @ColorRes strip: Int, lightButtons: Boolean) {
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        activity.setTheme(theme)
        val drawerLayout = AppDrawerLayout(activity)
        activity.setContentView(drawerLayout)

        MainNavDrawer.applySystemBarColors(activity.window, drawerLayout)

        assertEquals(activity.getColor(strip), drawerLayout.getNavigationBarColor())
        val insets = WindowCompat.getInsetsController(activity.window, drawerLayout)
        assertEquals(lightButtons, insets.isAppearanceLightNavigationBars)
        assertEquals(lightButtons, insets.isAppearanceLightStatusBars)
    }

    @Test
    fun theLightThemeGetsTheCanvasWithDarkIcons() =
        applyIn(R.style.AppTheme_Main, R.color.tk_canvas_light, lightButtons = true)

    @Test
    fun theDarkThemeGetsTheCanvasWithLightIcons() =
        applyIn(R.style.AppTheme_Main_Dark, R.color.tk_canvas_dark, lightButtons = false)

    /** A detail scene tints the status strip with its header; leaving it restores the canvas. */
    @Test
    fun aSceneColourTintsTheStatusStripUntilCleared() {
        for ((theme, canvas) in listOf(
            R.style.AppTheme_Main to R.color.tk_canvas_light,
            R.style.AppTheme_Main_Dark to R.color.tk_canvas_dark,
        )) {
            val activity = Robolectric.buildActivity(Activity::class.java).get()
            activity.setTheme(theme)
            val drawerLayout = AppDrawerLayout(activity)
            activity.setContentView(drawerLayout)
            MainNavDrawer.applySystemBarColors(activity.window, drawerLayout)

            val teal = activity.attrColor(R.attr.tealContainerColor)
            MainNavDrawer.applySceneStatusBarColor(drawerLayout, teal)
            assertEquals(teal, drawerLayout.getStatusBarColor())
            MainNavDrawer.applySceneStatusBarColor(drawerLayout, null)
            assertEquals(activity.getColor(canvas), drawerLayout.getStatusBarColor())
        }
    }
}
