package com.lanraragi.framework.lib.glgallery

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [GalleryView.currentScrollPosition]: the page and its scroll fraction come
 * from one frame and one volatile value, so the reader saves a fraction with
 * the page it belongs to.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScrollPositionTest {

    @get:Rule
    val renderThread = RenderThreadRule()

    @Test
    fun `a packed position unpacks to the same page and fraction`() {
        for (position in listOf(
            ScrollPosition(0, 0f),
            ScrollPosition(7, 0.52f),
            ScrollPosition(GalleryPageView.INVALID_INDEX, 0f),
            ScrollPosition(Int.MAX_VALUE, 1f),
            ScrollPosition(123_456, 0.0001f),
            // A sign bit in the fraction must not spill into the page bits.
            ScrollPosition(3, -0.25f),
        )) {
            assertEquals(position, ScrollPosition.unpack(ScrollPosition.pack(position.page, position.fraction)))
        }
    }

    @Test
    fun `no frame yet is no page`() {
        val view = GalleryViewHarness(GalleryView.LAYOUT_RIGHT_TO_LEFT).view
        assertEquals(ScrollPosition.NONE, view.currentScrollPosition)
    }

    @Test
    fun `a rendered frame publishes the page on screen`() {
        val harness = GalleryViewHarness(GalleryView.LAYOUT_TOP_TO_BOTTOM, START)
        harness.attach(WIDTH, HEIGHT)

        assertEquals(ScrollPosition(START, 0f), harness.view.currentScrollPosition)
    }

    /**
     * The fraction is of the page's own height, as the restore multiplies it
     * back by that height. The page is taller than the view, so dividing by
     * the view height would give another number.
     */
    @Test
    fun `a frame scrolled into a page publishes that page with the fraction of the page's height`() {
        val harness = GalleryViewHarness(GalleryView.LAYOUT_TOP_TO_BOTTOM, START) { setPageMinHeight(PAGE_HEIGHT) }
        harness.attach(WIDTH, HEIGHT)
        val view = harness.view
        assertEquals("page height", PAGE_HEIGHT, view.findPageByIndex(START)?.height)

        harness.render { view.onScroll(0f, SCROLL, 0f, SCROLL, WIDTH / 2f, HEIGHT / 2f) }

        val position = view.currentScrollPosition
        assertEquals(START, position.page)
        assertEquals(SCROLL / PAGE_HEIGHT, position.fraction, 0f)
    }

    private companion object {
        const val START = 12
        const val WIDTH = 1080
        const val HEIGHT = 2400
        const val PAGE_HEIGHT = 4000
        const val SCROLL = 1000f
    }
}
