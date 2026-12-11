package com.lanraragi.reader.ui.reader

import com.lanraragi.framework.lib.glgallery.GalleryView
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The page range the top bar shows: "3-4" while a two-page spread is on
 * screen, back to one page as soon as a single page is reported.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class GallerySliderShownPagesTest {

    private val slider = GallerySliderController()
    private var shown = ""

    init {
        slider.onPageChanged = { index, last, size, half ->
            shown = "$index-$last/$size" + if (half != GalleryView.HALF_WHOLE) ".$half" else ""
        }
        slider.size = 40
    }

    @Test
    fun `a spread reports both pages and the next single page reports one`() {
        slider.setShownPages(2, 3)
        assertEquals("2-3/40", shown)
        // The index notification that follows the spread one changes nothing.
        slider.currentIndex = 2
        assertEquals("2-3/40", shown)

        // Back to single pages (rotation, a wide page): only the index arrives.
        slider.currentIndex = 4
        assertEquals("4-4/40", shown)
    }

    @Test
    fun `turning back from a spread to a single page drops the old partner`() {
        slider.setShownPages(4, 5)
        slider.currentIndex = 3
        assertEquals("3-3/40", shown)
    }

    @Test
    fun `the last shown page is a spread's second page, else the current one`() {
        slider.setShownPages(20, 21)
        slider.currentIndex = 20
        assertEquals("the chapter list marks the chapter holding page 21", 21, slider.lastShownIndex)
        slider.currentIndex = 22
        assertEquals(22, slider.lastShownIndex)
    }

    @Test
    fun `a split page reports its half after its index, and the next page starts whole`() {
        slider.currentIndex = 7
        slider.setShownHalf(7, GalleryView.HALF_FIRST)
        assertEquals("7-7/40.1", shown)
        slider.setShownHalf(7, GalleryView.HALF_SECOND)
        assertEquals("7-7/40.2", shown)

        slider.currentIndex = 8
        assertEquals("a new page drops the old half", "8-8/40", shown)
        slider.setShownHalf(7, GalleryView.HALF_SECOND)
        assertEquals("a report for another page is stale", "8-8/40", shown)
        slider.setShownHalf(8, GalleryView.HALF_FIRST)
        assertEquals("8-8/40.1", shown)
        slider.setShownHalf(8, GalleryView.HALF_WHOLE)
        assertEquals("shown whole again", "8-8/40", shown)
    }

    @Test
    fun `a spread that loses its partner reports the page alone`() {
        slider.setShownPages(2, 3)
        slider.setShownPages(2, 2)
        assertEquals("2-2/40", shown)
    }
}
