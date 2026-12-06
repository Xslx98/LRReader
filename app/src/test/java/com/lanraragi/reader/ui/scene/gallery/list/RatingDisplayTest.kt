package com.lanraragi.reader.ui.scene.gallery.list

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The gallery list's rating slot (owner ruling 2026-12-06): unrated rows show
 * "Not rated" instead of five empty stars, and the setting hides both.
 */
class RatingDisplayTest {

    @Test
    fun `a real rating shows stars`() {
        assertEquals(RatingDisplay.STARS, ratingDisplay(0.5f, show = true))
        assertEquals(RatingDisplay.STARS, ratingDisplay(5f, show = true))
    }

    @Test
    fun `no rating shows the unrated text, not empty stars`() {
        assertEquals(RatingDisplay.UNRATED, ratingDisplay(0f, show = true))
        assertEquals(RatingDisplay.UNRATED, ratingDisplay(-1f, show = true))
        assertEquals(RatingDisplay.UNRATED, ratingDisplay(Float.NaN, show = true))
    }

    @Test
    fun `the setting hides rated and unrated rows alike`() {
        assertEquals(RatingDisplay.HIDDEN, ratingDisplay(4f, show = false))
        assertEquals(RatingDisplay.HIDDEN, ratingDisplay(0f, show = false))
    }
}
