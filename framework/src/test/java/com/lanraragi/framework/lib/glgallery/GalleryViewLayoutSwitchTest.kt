package com.lanraragi.framework.lib.glgallery

import android.graphics.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Changing the reading direction in the reader menu ([GalleryView.layoutMode])
 * keeps the page the reader is on, between the pager and the long strip and
 * between the pager's two directions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryViewLayoutSwitchTest {

    @get:Rule
    val renderThread = RenderThreadRule()

    private val listener = RecordingGalleryListener()
    private lateinit var harness: GalleryViewHarness
    private val view get() = harness.view

    private fun open(layoutMode: Int) {
        harness = GalleryViewHarness(layoutMode, START, FakeGalleryAdapter(SIZE), listener) {
            setPageMinHeight(STRIP_PAGE_HEIGHT)
            setScrollInterval(0)
        }
        harness.attach(WIDTH, HEIGHT)
        assertEquals(START, listener.currentIndex)
    }

    private fun switchTo(layoutMode: Int) {
        harness.render { view.layoutMode = layoutMode }
        assertEquals(layoutMode, view.layoutMode)
    }

    private fun bounds(page: Int): Rect? = view.findPageByIndex(page)?.bounds()

    private fun assertPagerShows(page: Int) {
        assertEquals(page, listener.currentIndex)
        assertEquals("page $page fills the screen", Rect(0, 0, WIDTH, HEIGHT), bounds(page))
    }

    private fun assertStripShows(page: Int) {
        assertEquals(page, listener.currentIndex)
        assertEquals("page $page starts at the top of the screen", 0, bounds(page)?.top)
        assertEquals("the next page follows below", STRIP_PAGE_HEIGHT, bounds(page + 1)?.top)
    }

    /** The pager turned one page with the right-hand key, then switched to the long strip. */
    private fun pagerPageOpensInTheStrip(pager: Int, pageOnTheRight: Int) {
        open(pager)
        harness.render { view.pageRight() }
        assertEquals("the page on the right", pageOnTheRight, listener.currentIndex)

        switchTo(GalleryView.LAYOUT_TOP_TO_BOTTOM)

        assertStripShows(pageOnTheRight)
    }

    @Test
    fun `the right-to-left pager's page opens at the top of the long strip`() {
        pagerPageOpensInTheStrip(GalleryView.LAYOUT_RIGHT_TO_LEFT, pageOnTheRight = START - 1)
    }

    @Test
    fun `the left-to-right pager's page opens at the top of the long strip`() {
        pagerPageOpensInTheStrip(GalleryView.LAYOUT_LEFT_TO_RIGHT, pageOnTheRight = START + 1)
    }

    private fun stripPageOpensInThePager(pager: Int) {
        open(GalleryView.LAYOUT_TOP_TO_BOTTOM)
        // Two pages and a half down the strip: page START + 2 is at the top edge.
        val dy = STRIP_PAGE_HEIGHT * 2.5f
        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        harness.render { view.onScroll(0f, dy, 0f, dy, WIDTH / 2f, HEIGHT / 2f) }
        view.onUp()
        harness.render()
        assertEquals(START + 2, listener.currentIndex)

        switchTo(pager)

        assertPagerShows(START + 2)
    }

    @Test
    fun `the page at the top of the long strip opens in the right-to-left pager`() {
        stripPageOpensInThePager(GalleryView.LAYOUT_RIGHT_TO_LEFT)
    }

    @Test
    fun `the page at the top of the long strip opens in the left-to-right pager`() {
        stripPageOpensInThePager(GalleryView.LAYOUT_LEFT_TO_RIGHT)
    }

    @Test
    fun `reversing the pager keeps the page and swaps its neighbours`() {
        open(GalleryView.LAYOUT_RIGHT_TO_LEFT)
        assertTrue("right to left, the next page is on the left", bounds(START + 1)!!.right <= 0)

        switchTo(GalleryView.LAYOUT_LEFT_TO_RIGHT)

        assertPagerShows(START)
        assertTrue("left to right, the next page is on the right", bounds(START + 1)!!.left >= WIDTH)
        assertTrue("and the previous one on the left", bounds(START - 1)!!.right <= 0)
    }

    private companion object {
        const val SIZE = 40
        const val START = 7
        const val WIDTH = 1080
        const val HEIGHT = 2400
        const val STRIP_PAGE_HEIGHT = 1000
    }
}
