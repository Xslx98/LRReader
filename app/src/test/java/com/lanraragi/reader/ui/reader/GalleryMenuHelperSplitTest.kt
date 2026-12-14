package com.lanraragi.reader.ui.reader

import android.app.Application
import android.os.Looper
import android.view.ContextThemeWrapper
import android.widget.Spinner
import androidx.appcompat.widget.SwitchCompat
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import com.lanraragi.reader.settings.ReadingSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The reader menu's "split wide pages" switch: stored and applied at once,
 * off in the long strip (which shows pages whole) with the choice kept.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GalleryMenuHelperSplitTest {

    private var applied = 0

    private val callback = object : GalleryMenuHelper.SettingsCallback {
        override fun onSettingsApplied(
            screenRotation: Int, layoutMode: Int, scaleMode: Int,
            startPosition: Int, keepScreenOn: Boolean,
            showClock: Boolean, showProgress: Boolean, showBattery: Boolean,
            showPageInterval: Boolean, volumePage: Boolean,
            reverseVolumePage: Boolean, readingFullscreen: Boolean,
            customScreenLightness: Boolean, screenLightness: Int,
            transferTime: Int
        ) {
            applied++
        }

        override fun onReadingFullscreenChanged() = Unit
    }

    private lateinit var helper: GalleryMenuHelper

    private fun open() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        helper = GalleryMenuHelper(ContextThemeWrapper(app, R.style.AppTheme), callback, null)
        shadowOf(Looper.getMainLooper()).idle()
        applied = 0
    }

    @Before
    fun setUp() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
        ReadingSettings.putSplitWidePages(false)
        ReadingSettings.putReadingDirection(GalleryView.LAYOUT_RIGHT_TO_LEFT)
        ReadingSettings.putSpreadReading(GalleryView.SPREAD_OFF)
        open()
    }

    @After
    fun tearDown() {
        ReadingSettings.putSplitWidePages(false)
        ReadingSettings.putReadingDirection(GalleryView.LAYOUT_RIGHT_TO_LEFT)
        ReadingSettings.putSpreadReading(GalleryView.SPREAD_OFF)
    }

    private val split: SwitchCompat get() = helper.view.findViewById(R.id.split_wide_pages)

    @Test
    fun `the switch is off by default and stores the choice when turned on`() {
        assertFalse(split.isChecked)
        assertTrue(split.isEnabled)
        split.isChecked = true
        assertTrue(ReadingSettings.getSplitWidePages())
        assertEquals("applied at once", 1, applied)
    }

    @Test
    fun `the long strip disables the switch and keeps the choice`() {
        split.isChecked = true
        helper.view.findViewById<Spinner>(R.id.reading_direction).setSelection(GalleryView.LAYOUT_TOP_TO_BOTTOM)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(split.isEnabled)
        assertTrue(split.isChecked)
        assertTrue(ReadingSettings.getSplitWidePages())
        assertFalse("the long strip splits nothing", ReadingSettings.isSplitWideEffective())

        ReadingSettings.putReadingDirection(GalleryView.LAYOUT_TOP_TO_BOTTOM)
        open()
        assertFalse("reopened in the long strip", split.isEnabled)
    }

    @Test
    fun `two-page reading always disables both switches and keeps the choice`() {
        split.isChecked = true
        val straighten = helper.view.findViewById<SwitchCompat>(R.id.straighten_sideways)
        helper.view.findViewById<Spinner>(R.id.two_page).setSelection(GalleryView.SPREAD_ALWAYS)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(split.isEnabled)
        assertFalse("straightening follows the split switch", straighten.isEnabled)
        assertTrue(split.isChecked)
        assertFalse("spreads always split nothing", ReadingSettings.isSplitWideEffective())

        helper.view.findViewById<Spinner>(R.id.two_page).setSelection(GalleryView.SPREAD_LANDSCAPE)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("spreads only in landscape leave portrait halves", split.isEnabled)
    }
}
