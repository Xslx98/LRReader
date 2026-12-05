package com.lanraragi.reader.ui

import android.view.View
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.annotation.ColorRes
import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.annotation.StringRes
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.widget.ThemeSwatchDrawable

/**
 * The theme row at the bottom of MainActivity's left drawer: the current
 * theme (icon, caption, name) on the left and one swatch dot per theme on the
 * right. The dots are a RadioGroup of platform RadioButtons, so TalkBack reads
 * them as a single-choice group ("Dark, radio button, not checked, 2 of 3").
 *
 * With follow-system on, the caption above the name says so.
 *
 * [onThemePicked] gets the picked theme and the dot that was tapped; it is
 * not called while binding, and a tap on the checked dot changes nothing.
 * [onSummaryClicked] runs on a tap on the left part.
 */
class DrawerThemeRow(
    private val row: View,
    private val onSummaryClicked: () -> Unit,
    private val onThemePicked: (theme: Int, dot: View) -> Unit,
) {

    private class Dot(
        @param:IdRes val id: Int,
        val theme: Int,
        @param:ColorRes val fill: Int,
        @param:ColorRes val stroke: Int,
        @param:StringRes val name: Int,
        @param:DrawableRes val icon: Int,
    )

    fun bind() {
        val context = row.context
        val current = AppearanceSettings.getTheme()
        val currentDot = dotFor(current)
        val name = context.getString(currentDot.name)
        val followSystem = AppearanceSettings.isThemeAutoSwitchAvailable()
        row.findViewById<ImageView>(R.id.theme_icon)?.setImageResource(currentDot.icon)
        row.findViewById<TextView>(R.id.theme_caption)?.setText(
            if (followSystem) R.string.nav_theme_follows_system else R.string.settings_eh_theme
        )
        row.findViewById<TextView>(R.id.theme_name)?.text = name
        row.findViewById<View>(R.id.theme_summary)?.apply {
            val theme = "${context.getString(R.string.settings_eh_theme)}: $name"
            contentDescription = if (followSystem) {
                "$theme, ${context.getString(R.string.settings_eh_theme_auto_switch)}"
            } else {
                theme
            }
            setOnClickListener { onSummaryClicked() }
        }

        val group = row.findViewById<RadioGroup>(R.id.theme_dots) ?: return
        val res = context.resources
        val ring = context.attrColor(R.attr.serverActiveNameColor)
        for (dot in DOTS) {
            group.findViewById<RadioButton>(dot.id)?.background = ThemeSwatchDrawable(
                fill = context.getColor(dot.fill),
                stroke = context.getColor(dot.stroke),
                ring = ring,
                discRadius = res.getDimension(R.dimen.nav_theme_dot_radius),
                strokeWidth = res.getDimension(R.dimen.nav_theme_dot_stroke),
                ringGap = res.getDimension(R.dimen.nav_theme_dot_ring_gap),
                ringWidth = res.getDimension(R.dimen.nav_theme_dot_ring_width),
            )
        }
        // Check before listening: binding must not count as a pick.
        group.setOnCheckedChangeListener(null)
        group.check(currentDot.id)
        group.setOnCheckedChangeListener { g, checkedId ->
            val dot = DOTS.firstOrNull { it.id == checkedId } ?: return@setOnCheckedChangeListener
            val view = g.findViewById<View>(checkedId)
            Haptics.tick(view)
            onThemePicked(dot.theme, view)
        }
    }

    private companion object {
        val DOTS = listOf(
            Dot(
                R.id.theme_light, AppearanceSettings.THEME_LIGHT, R.color.white,
                R.color.nav_theme_dot_stroke_on_light, R.string.settings_eh_theme_light, R.drawable.v_theme_light_x24,
            ),
            Dot(
                R.id.theme_dark, AppearanceSettings.THEME_DARK, R.color.grey_850,
                R.color.nav_theme_dot_stroke_on_dark, R.string.settings_eh_theme_dark, R.drawable.v_theme_dark_x24,
            ),
            Dot(
                R.id.theme_black, AppearanceSettings.THEME_BLACK, R.color.black,
                R.color.nav_theme_dot_stroke_on_dark, R.string.settings_eh_theme_black, R.drawable.v_theme_black_x24,
            ),
        )

        /** An unknown stored value shows as Light, the default theme. */
        fun dotFor(theme: Int): Dot = DOTS.firstOrNull { it.theme == theme } ?: DOTS.first()
    }
}
