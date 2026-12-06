package com.lanraragi.reader.ui

import android.R as AndroidR
import android.content.Context
import android.graphics.Color
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Text the UI review (2026-12-05) measured below WCAG AA (4.5:1) stays
 * readable in every theme: delete actions on cards and dialogs, Light's teal
 * text on cards, the yellow server badge, tag-group pills and the text on a
 * selected row. Since the Teal Ink redesign (2026-12-05) it also holds the
 * whole token table to its contrast floors.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ThemeContrastTest {

    /** What AppCompat's AlertDialog fills its window with (not the platform attr). */
    private val dialogSurface = androidx.appcompat.R.attr.colorBackgroundFloating

    private val themes = mapOf(
        "Light" to R.style.AppTheme,
        "Dark" to R.style.AppTheme_Dark,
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
    fun tagGroupPillsAndTheYellowBadgeAreReadable() {
        for ((name, theme) in themes) {
            val c = themed(theme)
            assertReadable("$name tag group", c.attrColor(R.attr.tagGroupTextColor), c.attrColor(R.attr.tagGroupBackgroundColor))
            assertReadable("$name yellow badge", c.attrColor(R.attr.serverBadge0Fg), c.attrColor(R.attr.serverBadge0Bg))
        }
    }

    private fun assertVisible(what: String, foreground: Int, background: Int, floor: Double = 3.0) {
        val ratio = ColorUtils.calculateContrast(foreground, background)
        assertTrue("$what: %.2f:1 < %.1f:1".format(ratio, floor), ratio >= floor)
    }

    /** Every text pair of the Teal Ink token table (plan-theme-redesign.md) reaches AA in both themes. */
    @Test
    fun tealInkTextPairsAreReadable() {
        for ((name, theme) in themes) {
            val c = themed(theme)
            val primary = c.attrColor(AndroidR.attr.textColorPrimary)
            val secondary = c.attrColor(AndroidR.attr.textColorSecondary)
            for ((surface, attr) in listOf(
                "canvas" to AndroidR.attr.colorBackground,
                "card" to R.attr.contentColorPrimary,
                "dialog" to dialogSurface,
                "drawer" to R.attr.drawerColor,
            )) {
                val bg = c.attrColor(attr)
                assertReadable("$name primary text on $surface", primary, bg)
                assertReadable("$name secondary text on $surface", secondary, bg)
                assertReadable("$name accent text on $surface", c.attrColor(R.attr.textColorThemeAccent), bg)
                assertReadable("$name info text on $surface", c.attrColor(R.attr.textColorThemePrimary2), bg)
            }
            assertReadable("$name toolbar title", primary, c.attrColor(R.attr.toolbarColor))
            assertReadable(
                "$name header text on the teal container",
                c.attrColor(R.attr.onTealContainerColor), c.attrColor(R.attr.tealContainerColor),
            )
            assertReadable(
                "$name drawer-header chip text",
                c.attrColor(R.attr.onTealContainerColor), c.attrColor(R.attr.contentColorPrimary),
            )
            assertReadable("$name tag value", c.attrColor(R.attr.tagTextColor), c.attrColor(R.attr.tagBackgroundColor))
            assertReadable("$name white text on a filled button", Color.WHITE, c.attrColor(R.attr.filledButtonColor))
            assertReadable("$name white text on a count pill", Color.WHITE, c.attrColor(R.attr.limitCountBgColor))
            assertReadable(
                "$name text on a filled MDC button",
                c.attrColor(com.google.android.material.R.attr.colorOnPrimary),
                c.attrColor(androidx.appcompat.R.attr.colorPrimary),
            )
            assertReadable(
                "$name source-deleted badge",
                c.attrColor(com.google.android.material.R.attr.colorOnError),
                c.attrColor(androidx.appcompat.R.attr.colorError),
            )
        }
    }

    /** Non-text marks the table sets a 3:1 floor for. */
    @Test
    fun tealInkIconsStarsAndChipsAreVisible() {
        for ((name, theme) in themes) {
            val c = themed(theme)
            val card = c.attrColor(R.attr.contentColorPrimary)
            assertVisible("$name FAB icon", c.attrColor(R.attr.iconColor), c.attrColor(R.attr.widgetColorThemePrimary))
            assertVisible("$name mini FAB icon", c.attrColor(androidx.appcompat.R.attr.colorAccent), c.attrColor(dialogSurface))
            assertVisible(
                "$name filled star on a card", c.attrColor(R.attr.ratingActiveColor), card,
                floor = if (theme == R.style.AppTheme) LIGHT_STAR_FLOOR else 3.0,
            )
            assertVisible("$name icon on a card", c.attrColor(R.attr.drawableColorPrimary), card)
            assertVisible("$name secondary icon on a card", c.attrColor(R.attr.drawableColorSecondary), card)
            assertVisible("$name toolbar icon", c.attrColor(R.attr.drawableColorPrimary), c.attrColor(R.attr.toolbarColor))
        }
        val dark = themed(R.style.AppTheme_Dark)
        assertVisible(
            "Dark namespace chip edge on a card",
            dark.attrColor(R.attr.tagGroupBackgroundColor), dark.attrColor(R.attr.contentColorPrimary),
        )
    }

    /** Reader chrome (Dark tokens in every reader theme) over a black page. */
    @Test
    fun readerChromeIsReadable() {
        for (theme in listOf(R.style.AppTheme_Gallery, R.style.AppTheme_Gallery_Dark)) {
            val c = themed(theme)
            val page = c.attrColor(AndroidR.attr.colorBackground)
            val bar = ColorUtils.compositeColors(c.getColor(R.color.gallery_top_bar_background), page)
            assertReadable("reader title on the top bar", c.attrColor(AndroidR.attr.textColorPrimary), bar)
            assertReadable("reader subtitle on the top bar", c.attrColor(AndroidR.attr.textColorSecondary), bar)
            assertReadable("page number on the slider", c.attrColor(AndroidR.attr.textColorPrimary), c.attrColor(R.attr.gallerySliderBackgroundColor))
            assertReadable(
                "return pill label",
                c.getColor(R.color.reader_return_content), c.attrColor(androidx.appcompat.R.attr.colorAccent),
            )
        }
    }

    @Test
    fun textOnASelectedRowIsReadable() {
        val selected = mapOf(
            "Light" to Triple(R.style.AppTheme, R.color.content_reactive_light, R.color.tk_selected_text_light),
            "Dark" to Triple(R.style.AppTheme_Dark, R.color.content_reactive_dark, R.color.tk_selected_text_dark),
        )
        for ((name, spec) in selected) {
            val c = themed(spec.first)
            val row = c.getColorStateList(spec.second)
                .getColorForState(intArrayOf(AndroidR.attr.state_activated), 0)
            assertReadable("$name text on a selected row", c.attrColor(AndroidR.attr.textColorPrimary), row)
            assertReadable("$name selected-row teal text", c.getColor(spec.third), row)
        }
        // Dark's accent itself stays readable on a selected row (Light uses the darker selected-row teal).
        val dark = themed(R.style.AppTheme_Dark)
        val darkRow = dark.getColorStateList(R.color.content_reactive_dark)
            .getColorForState(intArrayOf(AndroidR.attr.state_activated), 0)
        assertReadable("Dark teal text on a selected row", dark.attrColor(R.attr.textColorThemePrimary), darkRow)
    }

    /**
     * The plain-HTTP warning on a server row and the app-lock lockout text use
     * the theme's destructive red, not the platform `android:colorError` (a
     * bright orange, 2.6:1 on Light's selected row, seen in the Teal Ink
     * acceptance review).
     */
    @Test
    fun warningTextUsesTheThemeDestructiveColour() {
        val rows = mapOf(
            "Light" to (R.style.AppTheme to R.color.content_reactive_light),
            "Dark" to (R.style.AppTheme_Dark to R.color.content_reactive_dark),
        )
        for ((name, spec) in rows) {
            val c = themed(spec.first)
            val inflater = LayoutInflater.from(c)
            val destructive = c.attrColor(R.attr.destructiveColor)
            val warning = inflater.inflate(R.layout.item_server_profile, null)
                .findViewById<TextView>(R.id.server_unencrypted).currentTextColor
            val lockout = inflater.inflate(R.layout.scene_security, null)
                .findViewById<TextView>(R.id.lockout_text).currentTextColor
            assertEquals("$name HTTP warning colour", destructive, warning)
            assertEquals("$name lockout text colour", destructive, lockout)
            val selectedRow = c.getColorStateList(spec.second)
                .getColorForState(intArrayOf(AndroidR.attr.state_activated), 0)
            assertReadable("$name HTTP warning on a selected row", warning, selectedRow)
            assertReadable("$name HTTP warning on the canvas", warning, c.attrColor(AndroidR.attr.colorBackground))
        }
    }

    private companion object {
        /**
         * The Light filled star (#E8A317, 2.17:1 on a white card) sits below
         * the 3:1 non-text floor: the owner picked it from a palette on
         * 2026-12-06 because #B87A00 read too dark, knowing the floor had to
         * move for it. The detail page also states the rating as text ("3★").
         */
        const val LIGHT_STAR_FLOOR = 2.1
    }
}
