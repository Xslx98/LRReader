package com.lanraragi.reader.ui.fragment

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.ui.SettingsActivity
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DirectionFragmentTest {
    @get:Rule val appState = AppStateResetRule()

    @Test fun offShowsLegacyOnlyAndReenablingKeepsMuteAndMapping() {
        Settings.initialize(ApplicationProvider.getApplicationContext<Application>())
        val prefs = Settings.getPreferences()
        prefs.edit().putBoolean("direction_enabled", false).putInt("direction_strip", 0).apply()
        ServiceRegistry.initializeForTest(coroutine = CoroutineModule())
        val controller = Robolectric.buildActivity(SettingsActivity::class.java).setup()
        try {
            val fragment = DirectionFragment()
            controller.get().supportFragmentManager.beginTransaction().replace(R.id.settings, fragment).commitNow()
            fun click(index: Int) {
                fragment.preferenceScreen.getPreference(index).performClick()
                ShadowLooper.idleMainLooper()
            }
            assertEquals(2, fragment.preferenceScreen.preferenceCount)
            click(0)
            assertEquals(8, fragment.preferenceScreen.preferenceCount)
            click(4)
            click(0)
            assertEquals(2, fragment.preferenceScreen.preferenceCount)
            click(0)
            assertTrue(prefs.getBoolean("direction_muted", false))
            assertTrue(prefs.getBoolean("direction_retired", false))
            assertEquals(0, prefs.getInt("direction_strip", -1))
        } finally {
            controller.pause().stop().destroy()
        }
    }
}
