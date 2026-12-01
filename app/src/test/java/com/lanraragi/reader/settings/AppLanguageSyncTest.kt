package com.lanraragi.reader.settings

import android.app.LocaleManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.LocaleList
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Locks down the per-app language link (API 33+, system Settings → App
 * languages): [AppearanceSettings.appLanguageToTags] /
 * [AppearanceSettings.appLanguageFromTags] map between the picker's values and
 * the system's language list, and [AppearanceSettings.syncAppLanguage] decides
 * which side wins at each `attachBaseContext`. The case the mirror key exists
 * for: an upgrade (a stored choice, an empty system list) must keep the choice,
 * while a later reset to default on the system page must win.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AppLanguageSyncTest {

    private lateinit var context: Context
    private lateinit var prefs: SharedPreferences
    private lateinit var localeManager: LocaleManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs = PreferenceManager.getDefaultSharedPreferences(context)
        prefs.edit(commit = true) { clear() }
        // LocaleManager does not exist below API 33 (the sdk = [28] case).
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            localeManager = context.getSystemService(LocaleManager::class.java)
            localeManager.applicationLocales = LocaleList.getEmptyLocaleList()
        }
    }

    private fun storeLanguage(value: String) =
        prefs.edit(commit = true) { putString(AppearanceSettings.KEY_APP_LANGUAGE, value) }

    private fun storedLanguage() = prefs.getString(AppearanceSettings.KEY_APP_LANGUAGE, "system")

    private fun systemTags() = localeManager.applicationLocales.toLanguageTags()

    private fun setSystemTags(tags: String) {
        localeManager.applicationLocales = LocaleList.forLanguageTags(tags)
    }

    @Test
    fun everyPickerValue_roundTripsThroughTheSystemList() {
        val values = context.resources.getStringArray(R.array.app_language_entry_values)
        assertTrue("system" in values && values.size > 1)
        for (value in values) {
            val tags = AppearanceSettings.appLanguageToTags(value)
            assertEquals(value, AppearanceSettings.appLanguageFromTags(tags))
        }
        assertEquals("", AppearanceSettings.appLanguageToTags("system"))
    }

    @Test
    fun systemTags_withRegionOrScript_mapToThePickerValue() {
        val cases = mapOf(
            "zh-Hans-CN" to "zh-CN",
            "zh" to "zh-CN",
            "zh-Hans" to "zh-CN",
            "zh-TW" to "zh-TW",
            "zh-Hant" to "zh-TW",
            "zh-Hant-TW" to "zh-TW",
            "zh-HK" to "zh-HK",
            "zh-Hant-HK" to "zh-HK",
            "zh-MO" to "zh-HK",
            "en-US" to "en",
            "en-GB" to "en",
            "ja-JP" to "ja",
            "fr-CA" to "fr",
            "ko,en" to "ko",
            "pt-BR" to "system",
            "" to "system",
        )
        for ((tags, expected) in cases) {
            assertEquals(tags, expected, AppearanceSettings.appLanguageFromTags(tags))
        }
    }

    @Test
    fun upgrade_storedChoiceWithEmptySystemList_keepsTheChoiceAndWritesItToTheSystem() {
        storeLanguage("ja")

        assertEquals("ja", AppearanceSettings.syncAppLanguage(context, prefs))
        assertEquals("ja", systemTags())
        // Next start: both sides agree, nothing moves.
        assertEquals("ja", AppearanceSettings.syncAppLanguage(context, prefs))
        assertEquals("ja", storedLanguage())
    }

    @Test
    fun systemResetToDefault_afterTheChoiceWasMirrored_winsOverTheStoredChoice() {
        storeLanguage("ja")
        AppearanceSettings.syncAppLanguage(context, prefs)

        setSystemTags("")

        assertEquals("system", AppearanceSettings.syncAppLanguage(context, prefs))
        assertEquals("system", storedLanguage())
        assertEquals("", systemTags())
    }

    @Test
    fun systemPicksALanguage_thePreferenceFollows() {
        AppearanceSettings.syncAppLanguage(context, prefs)

        setSystemTags("zh-Hant-TW")

        assertEquals("zh-TW", AppearanceSettings.syncAppLanguage(context, prefs))
        assertEquals("zh-TW", storedLanguage())
        assertEquals("zh-TW", AppearanceSettings.syncAppLanguage(context, prefs))
    }

    @Test
    fun appSideChange_afterAMirror_isWrittenToTheSystem() {
        // The in-app picker and a backup restore both only write the preference.
        storeLanguage("ja")
        AppearanceSettings.syncAppLanguage(context, prefs)

        storeLanguage("fr")

        assertEquals("fr", AppearanceSettings.syncAppLanguage(context, prefs))
        assertEquals("fr", systemTags())
    }

    @Test
    fun inAppPicker_mirrorsBeforeTheRestart_andTheFreshProcessKeepsTheChoice() {
        storeLanguage("ja")
        AppearanceSettings.syncAppLanguage(context, prefs)

        storeLanguage("ko")
        AppearanceSettings.mirrorAppLanguageToSystem(context, "ko")
        assertEquals("ko", systemTags())

        assertEquals("ko", AppearanceSettings.syncAppLanguage(context, prefs))
        assertEquals("ko", storedLanguage())
        assertEquals("ko", systemTags())
    }

    @Test
    fun appSideResetToSystem_clearsTheSystemList() {
        storeLanguage("ko")
        AppearanceSettings.syncAppLanguage(context, prefs)

        storeLanguage("system")

        assertEquals("system", AppearanceSettings.syncAppLanguage(context, prefs))
        assertEquals("", systemTags())
    }

    @Test
    fun freshInstall_withAnEmptySystemList_followsTheSystem() {
        assertEquals("system", AppearanceSettings.syncAppLanguage(context, prefs))
        assertEquals("", systemTags())
        assertEquals("system", AppearanceSettings.syncAppLanguage(context, prefs))
    }

    @Test
    fun freshInstall_keepsALanguageAlreadySetOnTheSystemSide() {
        // Set on the system page before the first launch, or restored by the
        // system's own backup on a new phone.
        setSystemTags("ja-JP")

        assertEquals("ja", AppearanceSettings.syncAppLanguage(context, prefs))
        assertEquals("ja", storedLanguage())
        assertEquals("ja-JP", systemTags())
        // Mirrored: a later reset on the system page still wins.
        setSystemTags("")
        assertEquals("system", AppearanceSettings.syncAppLanguage(context, prefs))
    }

    @Test
    @Config(sdk = [28])
    fun belowApi33_returnsTheStoredValueAndWritesNothing() {
        storeLanguage("ja")

        assertEquals("ja", AppearanceSettings.syncAppLanguage(context, prefs))
        assertEquals(setOf(AppearanceSettings.KEY_APP_LANGUAGE), prefs.all.keys)
    }
}
