package com.lanraragi.reader.ui

import android.os.Parcelable
import android.util.SparseArray
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.ImageView
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import androidx.annotation.IdRes
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.widget.ThemeSwatchDrawable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The drawer's theme row: the dot of the stored theme is checked and drawn
 * with its ring, binding never counts as a pick, a tap on another dot reports
 * it, and the dots read as a radio group with 48dp targets.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DrawerThemeRowTest {

    private val picks = mutableListOf<Int>()
    private var summaryClicks = 0

    @Before
    fun setUp() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
        clearKeys()
    }

    @After
    fun tearDown() = clearKeys()

    private fun clearKeys() {
        Settings.getPreferences().edit()
            .remove(AppearanceSettings.KEY_THEME)
            .remove(AppearanceSettings.KEY_DARK_THEME_VARIANT)
            .remove(AppearanceSettings.KEY_THEME_AUTO_SWITCH)
            .commit()
    }

    private fun bindRow(theme: Int): View {
        AppearanceSettings.putTheme(theme)
        // AppCompat, like MainActivity: its inflater is the one that would
        // swap a bare RadioButton for MaterialRadioButton.
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        val activity = controller.get()
        activity.setTheme(R.style.AppTheme_Main)
        controller.create()
        activity.setContentView(R.layout.activity_main)
        val row = activity.findViewById<View>(R.id.theme_switch)
        DrawerThemeRow(row, onSummaryClicked = { summaryClicks++ }) { picked, _ -> picks += picked }.bind()
        return row
    }

    private fun View.dot(@IdRes id: Int): RadioButton = findViewById(id)

    private fun View.checkedId(): Int = findViewById<RadioGroup>(R.id.theme_dots).checkedRadioButtonId

    @Test
    fun theStoredThemesDotIsCheckedAndNamed() {
        val cases = listOf(
            Triple(AppearanceSettings.THEME_LIGHT, R.id.theme_light, R.string.settings_eh_theme_light),
            Triple(AppearanceSettings.THEME_DARK, R.id.theme_dark, R.string.settings_eh_theme_dark),
            Triple(AppearanceSettings.THEME_BLACK, R.id.theme_black, R.string.settings_eh_theme_black),
        )
        for ((theme, dotId, nameRes) in cases) {
            val row = bindRow(theme)
            assertEquals(dotId, row.checkedId())
            val name = row.context.getString(nameRes)
            assertEquals(name, row.findViewById<TextView>(R.id.theme_name).text.toString())
            assertTrue(row.findViewById<View>(R.id.theme_summary).contentDescription.endsWith(name))
            assertTrue(row.findViewById<ImageView>(R.id.theme_icon).drawable != null)
            val swatch = row.dot(dotId).background as ThemeSwatchDrawable
            assertTrue("the checked dot draws its ring", swatch.isChecked)
        }
        assertTrue("binding is not a pick", picks.isEmpty())
    }

    @Test
    fun anUnknownStoredValueShowsLight() {
        val row = bindRow(theme = 7)
        assertEquals(R.id.theme_light, row.checkedId())
        assertTrue(picks.isEmpty())
    }

    @Test
    fun tappingAnotherDotReportsItsTheme() {
        val row = bindRow(AppearanceSettings.THEME_LIGHT)
        row.dot(R.id.theme_black).performClick()
        assertEquals(listOf(AppearanceSettings.THEME_BLACK), picks)
        assertFalse((row.dot(R.id.theme_light).background as ThemeSwatchDrawable).isChecked)
    }

    @Test
    fun tappingTheCurrentDotDoesNothing() {
        val row = bindRow(AppearanceSettings.THEME_DARK)
        row.dot(R.id.theme_dark).performClick()
        assertTrue(picks.isEmpty())
    }

    @Test
    fun aRecreateAfterAThemeChangeElsewhereIsNoPick() {
        // Dark is on and its dot checked when the activity saves its views...
        val old = bindRow(AppearanceSettings.THEME_DARK)
        val saved = SparseArray<Parcelable>()
        old.rootView.saveHierarchyState(saved)
        // ...then Settings switches to Light and every activity is recreated.
        val row = bindRow(AppearanceSettings.THEME_LIGHT)
        row.rootView.restoreHierarchyState(saved)
        assertTrue("restoring the old dot is not a pick", picks.isEmpty())
        assertEquals(R.id.theme_light, row.checkedId())
    }

    @Test
    fun withFollowSystemOnTheCaptionSaysSo() {
        val off = bindRow(AppearanceSettings.THEME_BLACK)
        assertEquals(
            off.context.getString(R.string.settings_eh_theme),
            off.findViewById<TextView>(R.id.theme_caption).text.toString(),
        )

        Settings.putBoolean(AppearanceSettings.KEY_THEME_AUTO_SWITCH, true)
        val row = bindRow(AppearanceSettings.THEME_BLACK)
        val context = row.context
        val black = context.getString(R.string.settings_eh_theme_black)
        assertEquals(
            context.getString(R.string.nav_theme_follows_system),
            row.findViewById<TextView>(R.id.theme_caption).text.toString(),
        )
        assertEquals(black, row.findViewById<TextView>(R.id.theme_name).text.toString())
        val description = row.findViewById<View>(R.id.theme_summary).contentDescription.toString()
        assertTrue(description, description.contains(black))
        assertTrue(description, description.contains(context.getString(R.string.settings_eh_theme_auto_switch)))
    }

    @Test
    fun theSummaryOpensSettingsAndIsNoPick() {
        val row = bindRow(AppearanceSettings.THEME_LIGHT)
        val summary = row.findViewById<View>(R.id.theme_summary)
        assertTrue(summary.isClickable)
        summary.performClick()
        assertEquals(1, summaryClicks)
        assertTrue(picks.isEmpty())
    }

    @Test
    fun dotsAreRadioButtonsWithFullTouchTargets() {
        val row = bindRow(AppearanceSettings.THEME_DARK)
        val density = row.resources.displayMetrics.density
        for (id in listOf(R.id.theme_light, R.id.theme_dark, R.id.theme_black)) {
            val dot = row.dot(id)
            // Not MaterialRadioButton, which would tint its own button.
            assertEquals(RadioButton::class.java, dot.javaClass)
            val info = AccessibilityNodeInfo.obtain()
            dot.onInitializeAccessibilityNodeInfo(info)
            assertTrue(info.isCheckable)
            assertEquals(id == R.id.theme_dark, info.isChecked)
            assertTrue(dot.contentDescription.isNotEmpty())
            assertEquals(48 * density, dot.layoutParams.width.toFloat(), 0.5f)
            assertEquals(48 * density, dot.layoutParams.height.toFloat(), 0.5f)
        }
    }
}
