package com.lanraragi.reader.settings

import android.content.Context
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class DirectionDefaultsTest {
    private val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("direction", Context.MODE_PRIVATE)
    private val defaults = DirectionDefaults(prefs)

    @Test fun virginUsesAutoDespiteLanguageButUpgradeAndAmbiguityKeepLegacy() {
        prefs.edit().putString("language", "zh").apply()
        defaults.initialize(true, true, 1)
        assertTrue(prefs.getBoolean("direction_enabled", false))
        assertFalse(defaults.card(0, 1))
        for ((created, virgin) in listOf(false to true, true to false, false to false)) {
            prefs.edit().clear().apply()
            defaults.initialize(created, virgin, 0)
            assertFalse(prefs.getBoolean("direction_enabled", true))
            assertEquals(0, prefs.getInt("direction_ordinary", -1))
            assertTrue(defaults.card(0, 1))
        }
    }

    @Test fun explicitChoiceSurvivesInitializationAndReplay() {
        defaults.choose(false)
        prefs.edit().putInt("direction_ordinary", 2).apply()
        defaults.initialize(true, true, 0)
        defaults.initialize(true, true, 1)
        assertFalse(prefs.getBoolean("direction_enabled", true))
        assertEquals(2, prefs.getInt("direction_ordinary", -1))
        assertFalse(defaults.card(0, 1))
    }

    @Test fun snoozeAndMaximumCountVisibleSessionsOnly() {
        assertFalse(defaults.card(1, 1))
        defaults.initialize(false, true, 1)
        repeat(5) { assertTrue(defaults.card(1, 1)) }
        defaults.snooze(1)
        assertFalse(defaults.card(604800000, 2))
        assertTrue(defaults.card(604800001, 3))
        assertTrue(defaults.card(604800001, 4))
        assertTrue(defaults.card(604800002, 4))
        assertFalse(defaults.card(604800002, 5))
    }

    @Test fun permanentRetirementIsIndependentOfSuggestions() {
        defaults.initialize(false, true, 1)
        prefs.edit().putBoolean("direction_muted", true).apply()
        assertTrue(defaults.card(1, 1))
        defaults.retire()
        assertFalse(defaults.card(Long.MAX_VALUE, 2))
        defaults.choose(true)
        assertTrue(prefs.getBoolean("direction_muted", false))
    }
}
