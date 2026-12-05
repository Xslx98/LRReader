package com.lanraragi.reader.settings

import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.Settings
import com.lanraragi.reader.backup.BackupSetting
import com.lanraragi.reader.backup.BackupSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Locks down [AppearanceSettings.syncThemeWithSystem], [AppearanceSettings.pickTheme]
 * and the migration of the removed Black theme to Dark.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class ThemeAutoSwitchTest {

    @Before
    fun setUp() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
        clearKeys()
    }

    @After
    fun tearDown() {
        clearKeys()
    }

    private fun clearKeys() {
        Settings.getPreferences().edit()
            .remove(AppearanceSettings.KEY_THEME)
            .remove("dark_theme_variant")
            .remove(AppearanceSettings.KEY_THEME_AUTO_SWITCH)
            .apply()
    }

    @Test
    fun aStoredBlackThemeReadsAsDark() {
        Settings.putIntToStr(AppearanceSettings.KEY_THEME, 2)
        assertEquals(AppearanceSettings.THEME_DARK, AppearanceSettings.getTheme())
    }

    /** A backup made while Black was picked restores as Dark; its variant key is not taken. */
    @Test
    fun aBackupWithBlackRestoresAsDark() {
        val applied = BackupSettings.apply(
            Settings.getPreferences(),
            listOf(
                BackupSetting(AppearanceSettings.KEY_THEME, BackupSettings.TYPE_STRING, "2"),
                BackupSetting("dark_theme_variant", BackupSettings.TYPE_STRING, "2"),
            ),
        )
        assertEquals(1, applied)
        assertEquals(AppearanceSettings.THEME_DARK, AppearanceSettings.getTheme())
        assertFalse(Settings.getPreferences().contains("dark_theme_variant"))
    }

    @Test
    fun migrationRewritesBlackAsDarkAndDropsTheOldVariantKey() {
        Settings.putIntToStr(AppearanceSettings.KEY_THEME, 2)
        Settings.putIntToStr("dark_theme_variant", 2)
        AppearanceSettings.migrateLegacyTheme()
        assertEquals("1", Settings.getPreferences().getString(AppearanceSettings.KEY_THEME, null))
        assertFalse(Settings.getPreferences().contains("dark_theme_variant"))
    }

    @Test
    fun migrationLeavesLightAndDarkAlone() {
        for (theme in listOf(AppearanceSettings.THEME_LIGHT, AppearanceSettings.THEME_DARK)) {
            AppearanceSettings.putTheme(theme)
            AppearanceSettings.migrateLegacyTheme()
            assertEquals(theme, AppearanceSettings.getTheme())
        }
    }

    @Test
    fun darkSurvivesLightDarkRoundTrip() {
        AppearanceSettings.putTheme(AppearanceSettings.THEME_DARK)
        assertTrue(AppearanceSettings.syncThemeWithSystem(isSystemDark = false))
        assertEquals(AppearanceSettings.THEME_LIGHT, AppearanceSettings.getTheme())
        assertTrue(AppearanceSettings.syncThemeWithSystem(isSystemDark = true))
        assertEquals(AppearanceSettings.THEME_DARK, AppearanceSettings.getTheme())
    }

    @Test
    fun darkVariantDefaultsToDark() {
        AppearanceSettings.putTheme(AppearanceSettings.THEME_LIGHT)
        assertTrue(AppearanceSettings.syncThemeWithSystem(isSystemDark = true))
        assertEquals(AppearanceSettings.THEME_DARK, AppearanceSettings.getTheme())
    }

    @Test
    fun noChangeWhenAlreadyMatching() {
        AppearanceSettings.putTheme(AppearanceSettings.THEME_LIGHT)
        assertFalse(AppearanceSettings.syncThemeWithSystem(isSystemDark = false))
        assertEquals(AppearanceSettings.THEME_LIGHT, AppearanceSettings.getTheme())

        AppearanceSettings.putTheme(AppearanceSettings.THEME_DARK)
        assertFalse(AppearanceSettings.syncThemeWithSystem(isSystemDark = true))
        assertEquals(AppearanceSettings.THEME_DARK, AppearanceSettings.getTheme())
    }

    @Test
    fun theSystemsDarkModeIsReadFromTheSystemNotAFrozenContext() {
        val app = ApplicationProvider.getApplicationContext<android.content.Context>()
        // A configuration context (what the app's locale override makes) copies
        // uiMode once, here while the system is light.
        val frozen = app.createConfigurationContext(android.content.res.Configuration(app.resources.configuration))
        assertFalse(AppearanceSettings.isSystemInDarkMode())
        RuntimeEnvironment.setQualifiers("+night")
        assertTrue(AppearanceSettings.isSystemInDarkMode())
        assertFalse("the copy still says light", AppearanceSettings.getDarkModeStatus(frozen))
    }

    @Test
    fun aPickOnTheSystemsSideKeepsFollowing() {
        Settings.putBoolean(AppearanceSettings.KEY_THEME_AUTO_SWITCH, true)
        AppearanceSettings.putTheme(AppearanceSettings.THEME_LIGHT)
        assertFalse(AppearanceSettings.pickTheme(AppearanceSettings.THEME_DARK, isSystemDark = true))
        assertTrue(AppearanceSettings.isThemeAutoSwitchAvailable())
        assertEquals(AppearanceSettings.THEME_DARK, AppearanceSettings.getTheme())

        AppearanceSettings.putTheme(AppearanceSettings.THEME_LIGHT)
        assertFalse(AppearanceSettings.pickTheme(AppearanceSettings.THEME_LIGHT, isSystemDark = false))
        assertTrue(AppearanceSettings.isThemeAutoSwitchAvailable())
    }

    @Test
    fun aPickAgainstTheSystemEndsFollowing() {
        Settings.putBoolean(AppearanceSettings.KEY_THEME_AUTO_SWITCH, true)
        AppearanceSettings.putTheme(AppearanceSettings.THEME_DARK)
        assertTrue(AppearanceSettings.pickTheme(AppearanceSettings.THEME_LIGHT, isSystemDark = true))
        assertFalse(AppearanceSettings.isThemeAutoSwitchAvailable())
        assertEquals(AppearanceSettings.THEME_LIGHT, AppearanceSettings.getTheme())

        Settings.putBoolean(AppearanceSettings.KEY_THEME_AUTO_SWITCH, true)
        assertTrue(AppearanceSettings.pickTheme(AppearanceSettings.THEME_DARK, isSystemDark = false))
        assertFalse(AppearanceSettings.isThemeAutoSwitchAvailable())
        assertEquals(AppearanceSettings.THEME_DARK, AppearanceSettings.getTheme())
    }

    @Test
    fun withFollowSystemOffAPickEndsNothing() {
        assertFalse(AppearanceSettings.pickTheme(AppearanceSettings.THEME_LIGHT, isSystemDark = true))
        assertFalse(AppearanceSettings.isThemeAutoSwitchAvailable())
        assertEquals(AppearanceSettings.THEME_LIGHT, AppearanceSettings.getTheme())
    }
}
