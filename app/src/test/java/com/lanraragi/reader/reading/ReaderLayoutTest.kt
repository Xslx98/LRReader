package com.lanraragi.reader.reading

import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.framework.lib.image.PageFit
import com.lanraragi.reader.settings.ReadingSettings
import org.junit.Assert.*
import org.junit.Test

class ReaderLayoutTest {
    private val defaults = ReaderLayout(
        GalleryView.LAYOUT_RIGHT_TO_LEFT, GalleryView.SCALE_FIT, GalleryView.START_POSITION_TOP_RIGHT,
        GalleryView.SPREAD_OFF, firstAlone = true, split = true, straighten = true,
    )

    @Test
    fun explicitEqualValueSurvivesDefaultChangeAndSiblingsContinueInheriting() {
        val overrides = mapOf(ReadingSettings.KEY_READING_DIRECTION to defaults.direction)
        val changed = defaults.copy(direction = GalleryView.LAYOUT_LEFT_TO_RIGHT, scale = GalleryView.SCALE_FIT_WIDTH)
        val result = changed.resolve(overrides)
        assertEquals(defaults.direction, result.direction)
        assertEquals(PageFit.FIT_WIDTH, result.sampling.fit)
        assertEquals(changed, changed.resolve(emptyMap()))
        assertEquals(defaults, defaults.resolve(overrides))
    }

    @Test
    fun incompatibleModesSuppressSplitWithoutForgettingThePreference() {
        val layout = defaults.resolve(mapOf(
            ReadingSettings.KEY_SPREAD_READING to GalleryView.SPREAD_ALWAYS,
            ReadingSettings.KEY_SPREAD_FIRST_PAGE_ALONE to 0,
            ReadingSettings.KEY_STRAIGHTEN_SIDEWAYS to 0,
            ReadingSettings.KEY_SPLIT_WIDE_PAGES to 1,
            ReadingSettings.KEY_START_POSITION to GalleryView.START_POSITION_CENTER,
        ))
        assertFalse(defaults.copy(split = false).turnSideways)
        assertTrue(defaults.turnSideways)
        assertTrue(layout.split)
        assertFalse(layout.firstAlone)
        assertFalse(layout.straighten)
        assertEquals(GalleryView.START_POSITION_CENTER, layout.start)
        assertFalse(layout.sampling.splitWide)
        assertTrue(layout.copy(spread = GalleryView.SPREAD_OFF).sampling.splitWide)
        assertFalse(defaults.copy(direction = GalleryView.LAYOUT_TOP_TO_BOTTOM).sampling.splitWide)
    }
}
