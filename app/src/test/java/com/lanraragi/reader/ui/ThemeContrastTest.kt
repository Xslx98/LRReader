package com.lanraragi.reader.ui

import android.R as AndroidR
import android.content.Context
import android.view.ContextThemeWrapper
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Text the UI review (2026-12-05) measured below WCAG AA (4.5:1) stays
 * readable in every theme: delete actions on cards and dialogs, Light's teal
 * text on cards, the yellow server badge, tag-group pills and the text on a
 * selected row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ThemeContrastTest {

    /** What AppCompat's AlertDialog fills its window with (not the platform attr). */
    private val dialogSurface = androidx.appcompat.R.attr.colorBackgroundFloating

    private val themes = mapOf(
        "Light" to R.style.AppTheme,
        "Dark" to R.style.AppTheme_Dark,
        "Black" to R.style.AppTheme_Black,
    )

    private fun themed(theme: Int): Context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext(), theme)

    private fun assertReadable(what: String, foreground: Int, background: Int) {
        val ratio = ColorUtils.calculateContrast(foreground, background)
        assertTrue("$what: %.2f:1 < 4.5:1".format(ratio), ratio >= 4.5)
    }

    @Test
    fun deleteActionsAreReadableOnCardsAndDialogs() {
        for ((name, theme) in themes) {
            val c = themed(theme)
            val delete = c.attrColor(R.attr.destructiveColor)
            assertReadable("$name delete on a card", delete, c.attrColor(R.attr.contentColorPrimary))
            assertReadable("$name delete in a dialog", delete, c.attrColor(dialogSurface))
        }
    }

    @Test
    fun lightTealTextIsReadableOnCards() {
        val c = themed(R.style.AppTheme)
        assertReadable("Light teal text", c.attrColor(R.attr.textColorThemePrimary), c.attrColor(R.attr.contentColorPrimary))
        assertReadable("Light accent text", c.attrColor(R.attr.textColorThemeAccent), c.attrColor(R.attr.contentColorPrimary))
    }

    @Test
    fun tagGroupPillsAndTheYellowBadgeAreReadable() {
        for ((name, theme) in themes) {
            val c = themed(theme)
            assertReadable("$name tag group", c.attrColor(R.attr.tagGroupTextColor), c.attrColor(R.attr.tagGroupBackgroundColor))
            assertReadable("$name yellow badge", c.attrColor(R.attr.serverBadge0Fg), c.attrColor(R.attr.serverBadge0Bg))
        }
    }

    @Test
    fun textOnASelectedDarkRowIsReadable() {
        val selected = mapOf(
            "Dark" to (R.style.AppTheme_Dark to R.color.content_reactive_dark),
            "Black" to (R.style.AppTheme_Black to R.color.content_reactive_black),
        )
        for ((name, pair) in selected) {
            val c = themed(pair.first)
            val row = c.getColorStateList(pair.second)
                .getColorForState(intArrayOf(AndroidR.attr.state_activated), 0)
            assertReadable("$name text on a selected row", c.attrColor(AndroidR.attr.textColorPrimary), row)
            assertReadable("$name teal text on a selected row", c.attrColor(R.attr.textColorThemePrimary), row)
        }
    }

    @Test
    fun blackDialogsStandOffThePureBlackWindow() {
        val c = themed(R.style.AppTheme_Black)
        assertNotEquals(c.attrColor(AndroidR.attr.windowBackground), c.attrColor(dialogSurface))
    }
}
