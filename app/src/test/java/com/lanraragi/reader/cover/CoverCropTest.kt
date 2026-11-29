package com.lanraragi.reader.cover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** [CoverCrop] (owner decision 2026-11-29): when a cover is cropped, and where. */
class CoverCropTest {

    @Test
    fun aThumbnailTallerThanTwoAndAHalfWidths_orNarrowerThan120px_needsTheCrop() {
        assertTrue("a long strip in the 500 x 1000 box", CoverCrop.needsCrop(100, 1000))
        assertTrue("too narrow to read", CoverCrop.needsCrop(110, 200))
        assertFalse("an ordinary page", CoverCrop.needsCrop(350, 500))
        assertFalse("exactly 2.5", CoverCrop.needsCrop(200, 500))
        assertFalse("undecodable bounds", CoverCrop.needsCrop(-1, -1))
    }

    @Test
    fun theCardIsCentredOnWhatTheReaderShows() {
        // Page 10 widths tall: a card is 0.15 of it; shown 0.40..0.60 → card 0.425..0.575.
        assertEquals(0.425f, CoverCrop.topFraction(0.4f, 0.6f, aspect = 10f), 1e-6f)
    }

    @Test
    fun theCardStaysInsideThePage() {
        assertEquals(0f, CoverCrop.topFraction(0f, 0.05f, aspect = 10f), 0f)
        assertEquals(0.85f, CoverCrop.topFraction(0.95f, 1f, aspect = 10f), 1e-6f)
        assertEquals("no taller than a card", 0f, CoverCrop.topFraction(0.2f, 0.8f, aspect = 1.4f), 0f)
    }

    @Test
    fun rowsAreACardTallFromTheTop_clampedToThePage() {
        assertEquals(500 until 650, CoverCrop.rows(100, 1000, topFraction = 0.5f))
        assertEquals("past the end slides back", 850 until 1000, CoverCrop.rows(100, 1000, topFraction = 0.95f))
        assertEquals("a short page is whole", 0 until 120, CoverCrop.rows(100, 120, topFraction = 0.5f))
    }
}
