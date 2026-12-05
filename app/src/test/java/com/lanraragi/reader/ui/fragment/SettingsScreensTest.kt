package com.lanraragi.reader.ui.fragment

import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceManager
import androidx.preference.TwoStatePreference
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.preference.SeekBarPreference
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.settings.GuideSettings
import com.lanraragi.reader.settings.ReadingSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * What the settings screens hold after the UI review (2026-12): the reader's
 * own switches and slider values on Read, a way to see the gesture guide
 * again, and the app language under Display rather than Advanced.
 *
 * Hosted like [AboutFragmentAutoCheckTest]: a bare themed activity, the
 * fragment only CREATED (onCreatePreferences runs from onCreate).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SettingsScreensTest {

    private lateinit var controller: ActivityController<AppCompatActivity>

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        Settings.initialize(context)
        Settings.getPreferences().edit().clear().commit()
        ReadingSettings.initialize()
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        controller.create()
    }

    @After
    fun tearDown() {
        Settings.getPreferences().edit().clear().commit()
        ReadingSettings.initialize()
    }

    private fun <T : PreferenceFragmentCompat> host(fragment: T): T {
        controller.get().supportFragmentManager.beginTransaction()
            .add(fragment as Fragment, "screen")
            .commitNow()
        ShadowLooper.idleMainLooper()
        return fragment
    }

    @Test
    fun readHasTheReadersSwitches_withTheReadersDefaults() {
        // Read before the screen exists: its XML defaults are persisted on attach.
        val expected = mapOf(
            ReadingSettings.KEY_READER_CONTINUATION to ReadingSettings.getReaderContinuation(),
            ReadingSettings.KEY_READER_CONTINUATION_SWIPE to ReadingSettings.getReaderContinuationSwipe(),
            ReadingSettings.KEY_READER_STAMPS to ReadingSettings.getReaderStamps(),
        )
        val fragment = host(ReadFragment())
        for ((key, value) in expected) {
            val switch = fragment.findPreference<TwoStatePreference>(key)
            assertNotNull(key, switch)
            assertEquals(key, value, switch!!.isChecked)
        }
    }

    /** Nothing stored: the sliders sat at 0 while the reader used 2 s and 50. */
    @Test
    fun readSlidersStartAtTheReadersDefaults() {
        val transferTime = ReadingSettings.getStartTransferTime()
        val lightness = ReadingSettings.getScreenLightness()
        val fragment = host(ReadFragment())
        val slider = { key: String -> fragment.findPreference<SeekBarPreference>(key)!!.progress }
        assertEquals(transferTime, slider(ReadingSettings.KEY_START_TRANSFER_TIME))
        assertEquals(lightness, slider(ReadingSettings.KEY_SCREEN_LIGHTNESS))
    }

    @Test
    fun readSlidersShowTheirValues() {
        val fragment = host(ReadFragment())
        val transfer = fragment.findPreference<SeekBarPreference>(ReadingSettings.KEY_START_TRANSFER_TIME)!!
        val lightness = fragment.findPreference<SeekBarPreference>(ReadingSettings.KEY_SCREEN_LIGHTNESS)!!
        assertEquals("2 s", transfer.valueFormatter!!(2).toString())
        assertEquals("100%", lightness.valueFormatter!!(200).toString())
        assertEquals("50%", lightness.valueFormatter!!(100).toString())
        assertEquals("0%", lightness.valueFormatter!!(0).toString())
    }

    @Test
    fun theGestureGuideEntryShowsTheGuideAgain() {
        GuideSettings.putGuideGallery(false)
        val fragment = host(ReadFragment())

        fragment.findPreference<Preference>(ReadFragment.KEY_SHOW_GESTURE_GUIDE)!!.performClick()

        assertTrue(GuideSettings.getGuideGallery())
    }

    @Test
    fun theAppLanguageIsUnderDisplay_notAdvanced() {
        assertNotNull(host(AppearanceFragment()).findPreference(AppearanceSettings.KEY_APP_LANGUAGE))
        // Advanced's backup controller needs the app's services: read its XML instead.
        val activity = controller.get()
        val advanced = PreferenceManager(activity).inflateFromResource(activity, R.xml.advanced_settings, null)
        assertNull(advanced.findPreference(AppearanceSettings.KEY_APP_LANGUAGE))
    }
}
