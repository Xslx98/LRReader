package com.lanraragi.reader.ui.scene

import android.view.ContextThemeWrapper
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * RES-4 regression lock: the server-list row colors must resolve from the
 * ACTIVITY THEME (manual in-app theme setting), never from -night resources.
 * A theme missing one of these items would resolve to 0 — these assertions
 * fail the build if either base theme loses an item.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class ServerListThemeColorsTest {

    private fun themed(styleRes: Int) = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext(), styleRes
    )

    @Test
    fun activeRowBg_resolvesPerTheme() {
        val light = themed(R.style.AppTheme)
        assertEquals(light.getColor(R.color.tk_selected_light), light.attrColor(R.attr.serverActiveRowBg))
        val dark = themed(R.style.AppTheme_Dark)
        assertEquals(dark.getColor(R.color.tk_selected_dark), dark.attrColor(R.attr.serverActiveRowBg))
    }

    @Test
    fun activeNameColor_isReadableOnTheActiveRow() {
        for (theme in listOf(R.style.AppTheme, R.style.AppTheme_Dark)) {
            val c = themed(theme)
            val name = c.attrColor(R.attr.serverActiveNameColor)
            val row = c.attrColor(R.attr.serverActiveRowBg)
            val ratio = ColorUtils.calculateContrast(name, row)
            assertTrue("active name %.2f:1 on its row".format(ratio), ratio >= 4.5)
        }
    }

    @Test
    fun themeTextColors_resolveNonZero_andDifferAcrossLightDark() {
        val lightPrimary = themed(R.style.AppTheme).attrColor(android.R.attr.textColorPrimary)
        val darkPrimary = themed(R.style.AppTheme_Dark).attrColor(android.R.attr.textColorPrimary)
        assertNotEquals(0, lightPrimary)
        assertNotEquals(0, darkPrimary)
        assertNotEquals(
            "light and dark textColorPrimary must differ", lightPrimary, darkPrimary
        )
        val lightSecondary = themed(R.style.AppTheme).attrColor(android.R.attr.textColorSecondary)
        assertNotEquals(0, lightSecondary)
        assertNotEquals(
            "primary and secondary must differ in the light theme",
            lightPrimary, lightSecondary
        )
    }
}
