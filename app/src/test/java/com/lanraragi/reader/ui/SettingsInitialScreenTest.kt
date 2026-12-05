package com.lanraragi.reader.ui

import com.lanraragi.reader.R
import com.lanraragi.reader.ui.fragment.AdvancedFragment
import com.lanraragi.reader.ui.fragment.AppearanceFragment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The screens Settings can be opened on directly, and what an unknown name opens. */
class SettingsInitialScreenTest {

    @Test
    fun appearanceOpensTheAppearanceScreen() {
        val (fragment, title) = SettingsActivity.initialScreen(SettingsActivity.SCREEN_APPEARANCE)!!
        assertTrue(fragment is AppearanceFragment)
        assertEquals(R.string.settings_eh, title)
    }

    @Test
    fun advancedOpensTheAdvancedScreen() {
        val (fragment, title) = SettingsActivity.initialScreen(SettingsActivity.SCREEN_ADVANCED)!!
        assertTrue(fragment is AdvancedFragment)
        assertEquals(R.string.settings_advanced, title)
    }

    @Test
    fun noOrAnUnknownNameOpensTheHeaders() {
        assertNull(SettingsActivity.initialScreen(null))
        assertNull(SettingsActivity.initialScreen("nope"))
    }
}
