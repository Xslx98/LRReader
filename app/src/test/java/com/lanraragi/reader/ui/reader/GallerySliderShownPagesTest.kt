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
    private val history = mutableListOf<String>()

    init {
        slider.onPageChanged = { index, last, size, half ->
            shown = "$index-$last/$size" + if (half != GalleryView.HALF_WHOLE) ".$half" else ""
            history += shown
        }
        slider.size = 40
    }

    @Test
    fun `a spread reports both pages and the next single page reports one`() {
        history.clear()
        slider.setShownPages(2, 3)
        assertEquals("2-3/40", shown)
        // The index notification that follows the spread one changes nothing.
        slider.currentIndex = 2
        assertEquals("told once", listOf("2-3/40"), history)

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
    fun `a split page reported with its half before its index is never shown whole`() {
        slider.currentIndex = 6
        history.clear()
        // GalleryView's order: the half first, then the index.
        slider.setShownHalf(7, GalleryView.HALF_FIRST)
        slider.currentIndex = 7
        assertEquals("told once", listOf("7-7/40.1"), history)
        assertEquals("the slider follows the new page", 7, slider.currentIndex)

        slider.setShownHalf(7, GalleryView.HALF_SECOND)
        assertEquals("a half turn", "7-7/40.2", shown)

        history.clear()
        slider.setShownHalf(8, GalleryView.HALF_SECOND)
        slider.currentIndex = 8
        assertEquals("a split page after a split page", listOf("8-8/40.2"), history)

        history.clear()
        slider.setShownHalf(9, GalleryView.HALF_WHOLE)
        assertEquals("a whole page clears the half with its report", "9-9/40", shown)
        slider.currentIndex = 9
        assertEquals(listOf("9-9/40"), history)

        slider.currentIndex = 10
        assertEquals("a page reported alone starts whole", "10-10/40", shown)
    }

    @Test
    fun `a spread drops the half of the split page it replaces`() {
        slider.setShownHalf(2, GalleryView.HALF_FIRST)
        slider.setShownPages(2, 3)
        assertEquals("2-3/40", shown)
        assertEquals(GalleryView.HALF_WHOLE, slider.currentHalf)
    }

    @Test
    fun `a spread that loses its partner reports the page alone`() {
        slider.setShownPages(2, 3)
        slider.setShownPages(2, 2)
        assertEquals("2-2/40", shown)
    }
}
