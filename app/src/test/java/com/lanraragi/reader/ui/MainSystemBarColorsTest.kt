package com.lanraragi.reader.ui

import android.app.Activity
import androidx.annotation.ColorRes
import androidx.annotation.StyleRes
import androidx.core.view.WindowCompat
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
 * it takes the theme's navigation bar colour, with dark buttons on a light
 * theme so they stay readable when the system is in night mode.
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
        assertEquals(
            lightButtons,
            WindowCompat.getInsetsController(activity.window, drawerLayout).isAppearanceLightNavigationBars,
        )
    }

    @Test
    fun theLightThemeGetsAWhiteStripWithDarkButtons() =
        applyIn(R.style.AppTheme_Main, R.color.white, lightButtons = true)

    @Test
    fun theDarkThemeGetsAGreyStripWithLightButtons() =
        applyIn(R.style.AppTheme_Main_Dark, R.color.grey_850, lightButtons = false)

    @Test
    fun theBlackThemeGetsABlackStripWithLightButtons() =
        applyIn(R.style.AppTheme_Main_Black, android.R.color.black, lightButtons = false)
}
