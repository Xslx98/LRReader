package com.lanraragi.reader.widget

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The list rows' star rating reads as words (audit 2026-11-30 P1-13). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class SimpleRatingViewDescriptionTest {

    private val view = SimpleRatingView(ApplicationProvider.getApplicationContext<Context>())

    @Test
    fun anUnratedViewSaysSo() {
        assertEquals("Not rated", view.contentDescription)
    }

    @Test
    fun theDescriptionFollowsTheStarsDrawn() {
        view.setRating(4f)
        assertEquals("Rated 4 out of 5", view.contentDescription)

        // Drawn as three and a half stars.
        view.setRating(3.2f)
        assertEquals("Rated 3.5 out of 5", view.contentDescription)

        view.setRating(0f)
        assertEquals("Not rated", view.contentDescription)
    }

    @Test
    @Config(qualifiers = "de")
    fun theHalfStarUsesTheLocalesDecimalMark() {
        view.setRating(3.5f)
        assertEquals("Bewertet mit 3,5 von 5", view.contentDescription)
    }
}
