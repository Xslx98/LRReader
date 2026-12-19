package com.lanraragi.framework.lib.glgallery

import com.lanraragi.framework.lib.glview.widget.GLEdgeView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Long-strip reading (top to bottom) as the reader sees it: where a page
 * key, a tap zone or a drag leaves the strip at the first page, in the
 * middle and at the last page, and when the end of the book is reported.
 *
 * Pages never load here, so each is [pageHeight] tall and the strip is one
 * column of them [GAP] apart. A position is the strip's pixel row at the top
 * of the screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScrollNavigationTest {

    @get:Rule
    val renderThread = RenderThreadRule()

    private val listener = RecordingGalleryListener()
    private lateinit var harness: GalleryViewHarness
    private var pageHeight = 0
    private val view get() = harness.view

    private fun open(pageHeight: Int, startPage: Int = 0) {
        this.pageHeight = pageHeight
        harness = GalleryViewHarness(GalleryView.LAYOUT_TOP_TO_BOTTOM, startPage, FakeGalleryAdapter(SIZE), listener) {
            setPageMinHeight(pageHeight)
            setScrollInterval(GAP)
        }
        harness.attach(WIDTH, HEIGHT)
        assertEquals("page height", pageHeight, view.findPageByIndex(startPage)?.height)
    }

    private fun topOf(page: Int): Int = pageHeight.let { (it + GAP) * page }

    /** The strip row at the top of the screen, from the first page on screen. */
    private fun position(): Int {
        val current = listener.currentIndex
        val page = view.findPageByIndex(current) ?: throw AssertionError("page $current is not laid out")
        assertEquals("the reported page is the one the view reads back", current, view.currentScrollPosition.page)
        return topOf(current) - page.bounds().top
    }

    /** The row at the top of the screen when the last page's bottom is at the screen's bottom. */
    private fun endPosition(): Int = topOf(SIZE - 1) + pageHeight - HEIGHT

    private fun keyNext() = harness.render { view.pageRight() }

    private fun keyPrevious() = harness.render { view.pageLeft() }

    private fun tap(x: Float) = harness.render { view.onSingleTapConfirmed(x, HEIGHT * 0.75f) }

    /** One finger drag; [dy] > 0 moves the strip on (the finger goes up). */
    private fun drag(dy: Float) {
        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        harness.render { view.onScroll(0f, dy, 0f, dy, WIDTH / 2f, HEIGHT / 2f) }
        view.onUp()
        harness.settle()
    }

    @Test
    fun `opens with the start page at the top of the screen`() {
        open(TALL, startPage = 2)

        assertEquals(2, listener.currentIndex)
        assertEquals(topOf(2), position())
        assertFalse(view.isReachEnd)
    }

    /**
     * A page taller than the screen: the key first shows the rest of the
     * page, then moves on by a screen less the gap, so no row is skipped.
     */
    @Test
    fun `the next key shows the rest of a tall page, then moves on by a screen`() {
        open(TALL)

        keyNext()
        assertEquals("the bottom of page 0 is at the bottom of the screen", TALL - HEIGHT, position())

        keyNext()
        assertEquals("one screen less the gap further", TALL - HEIGHT + HEIGHT - GAP, position())
        assertEquals("the last rows of page 0 are still on screen", 0, listener.currentIndex)

        keyNext()
        assertEquals("the bottom of page 1 is at the bottom of the screen", topOf(1) + TALL - HEIGHT, position())
        assertEquals(1, listener.currentIndex)
        assertEquals("no end of the book in the middle", 0, listener.transferDone)
    }

    @Test
    fun `the previous key goes to the top of the page, then back by a screen`() {
        open(TALL, startPage = 1)
        keyNext()
        assertEquals(topOf(1) + TALL - HEIGHT, position())

        keyPrevious()
        assertEquals("the top of page 1 is at the top of the screen", topOf(1), position())

        keyPrevious()
        assertEquals("one screen less the gap back", topOf(1) - (HEIGHT - GAP), position())
        assertEquals(0, listener.currentIndex)

        keyPrevious()
        assertEquals("the top of page 0", 0, position())
    }

    @Test
    fun `the tap zones page like the keys`() {
        open(TALL)

        tap(RIGHT_ZONE_X)
        assertEquals(TALL - HEIGHT, position())

        tap(LEFT_ZONE_X)
        assertEquals(0, position())
    }

    /**
     * Pages shorter than the screen: the key brings the bottom of the page
     * cut by the screen's bottom edge into view, one page a press.
     */
    @Test
    fun `the next key shows the page cut by the bottom edge whole`() {
        open(SHORT)
        // 2400 rows show pages 0 and 1 whole and the top of page 2.
        keyNext()
        assertEquals("the bottom of page 2 is at the bottom of the screen", topOf(2) + SHORT - HEIGHT, position())

        keyNext()
        assertEquals("the bottom of page 3 is at the bottom of the screen", topOf(3) + SHORT - HEIGHT, position())
    }

    private fun pageForwardThroughTheBook(height: Int) {
        open(height)
        var at = position()
        var presses = 0
        while (at < endPosition()) {
            assertFalse("not the end at row $at", view.isReachEnd)
            keyNext()
            val now = position()
            assertTrue("press ${presses + 1} moved on from row $at to $now", now > at)
            assertTrue("press ${presses + 1} skipped rows: $at to $now", now - at <= HEIGHT)
            assertEquals("no end of the book before the end", 0, listener.transferDone)
            at = now
            presses++
            assertTrue("still paging after $presses presses", presses < MAX_PRESSES)
        }
        assertEquals("stops with the last page's bottom at the screen's bottom", endPosition(), at)
        assertTrue("the end of the book", view.isReachEnd)

        keyNext()
        assertEquals("a key past the end reports the end once", 1, listener.transferDone)
        assertEquals("and does not move the strip", endPosition(), position())
    }

    @Test
    fun `paging forward through tall pages never sticks or skips and ends at the bottom of the last page`() {
        pageForwardThroughTheBook(TALL)
    }

    @Test
    fun `paging forward through short pages never sticks or skips and ends at the bottom of the last page`() {
        pageForwardThroughTheBook(SHORT)
    }

    private fun pageBackThroughTheBook(height: Int) {
        open(height, startPage = SIZE - 1)
        keyNext() // down to the very end
        var at = position()
        var presses = 0
        while (at > 0) {
            keyPrevious()
            val now = position()
            assertTrue("press ${presses + 1} moved back from row $at to $now", now < at)
            assertTrue("press ${presses + 1} skipped rows: $at to $now", at - now <= HEIGHT)
            at = now
            presses++
            assertTrue("still paging after $presses presses", presses < MAX_PRESSES)
        }
        assertEquals(0, listener.currentIndex)

        keyPrevious()
        assertEquals("a key before the first page does not move the strip", 0, position())
        assertFalse("the first page is not the end of the book", view.isReachEnd)
    }

    @Test
    fun `paging back through tall pages never sticks or skips and ends at the top of the first page`() {
        pageBackThroughTheBook(TALL)
    }

    @Test
    fun `paging back through short pages never sticks or skips and ends at the top of the first page`() {
        pageBackThroughTheBook(SHORT)
    }

    /** The end is the bottom of the last page: its top on screen is not enough when it is taller than the screen. */
    @Test
    fun `the last page is the end of the book only once its bottom is on screen`() {
        open(TALL, startPage = SIZE - 1)
        assertEquals(topOf(SIZE - 1), position())
        assertFalse("the bottom of the last page is below the screen", view.isReachEnd)

        keyNext()
        assertEquals(endPosition(), position())
        assertTrue(view.isReachEnd)
        assertEquals("reaching the end is not yet a turn past it", 0, listener.transferDone)

        keyNext()
        assertEquals(1, listener.transferDone)
    }

    @Test
    fun `a drag moves the strip by the finger's distance, across pages`() {
        open(TALL, startPage = 1)

        // Further than the pages kept laid out around the screen.
        drag(DRAG)
        assertEquals(topOf(1) + DRAG.toInt(), position())
        assertEquals(3, listener.currentIndex)

        drag(-DRAG)
        assertEquals(topOf(1), position())
        assertEquals(1, listener.currentIndex)
    }

    /** Finger moves arrive a few rows at a time; none of them may move the strip further than the finger went. */
    @Test
    fun `a slow drag moves the strip with the finger at every step, both ways`() {
        open(TALL, startPage = 2)
        val start = position()
        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        for (step in 1..STEPS) {
            harness.render { view.onScroll(0f, STEP, 0f, STEP, WIDTH / 2f, HEIGHT / 2f) }
            assertEquals("after $step steps on", start + step * STEP.toInt(), position())
        }
        for (step in 1..2 * STEPS) {
            harness.render { view.onScroll(0f, -STEP, 0f, -STEP, WIDTH / 2f, HEIGHT / 2f) }
            assertEquals("after $step steps back", start + (STEPS - step) * STEP.toInt(), position())
        }
        view.onUp()
    }

    /** At either end the strip stays put and the pull shows as the edge glow. */
    @Test
    fun `a drag stops at the top of the first page and at the bottom of the last`() {
        open(TALL)
        val edge = view.edgeView

        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        harness.render { view.onScroll(0f, -DRAG, 0f, -DRAG, WIDTH / 2f, HEIGHT / 2f) }
        assertEquals("pulled down at the top", 0, position())
        assertFalse("the top edge glows", edge.isFinished(GLEdgeView.TOP))
        assertTrue(edge.isFinished(GLEdgeView.BOTTOM))
        view.onUp()
        harness.settle()

        val pastTheEnd = topOf(SIZE).toFloat()
        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        harness.render { view.onScroll(0f, pastTheEnd, 0f, pastTheEnd, WIDTH / 2f, HEIGHT / 2f) }
        assertEquals("pulled up past the end", endPosition(), position())
        assertFalse("the bottom edge glows", edge.isFinished(GLEdgeView.BOTTOM))
        view.onUp()
        harness.settle()

        // Already at the end: a pull of a few rows moves nothing either.
        assertTrue("the glow of the first pull is over", edge.isFinished(GLEdgeView.BOTTOM))
        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        harness.render { view.onScroll(0f, STEP, 0f, STEP, WIDTH / 2f, HEIGHT / 2f) }
        assertEquals("pulled up at the end", endPosition(), position())
        assertFalse("the bottom edge glows again", edge.isFinished(GLEdgeView.BOTTOM))
        view.onUp()
        harness.settle()

        assertTrue(view.isReachEnd)
        assertEquals("a pull past the end is not a page key", 0, listener.transferDone)
    }

    /** A book whose page list can go away, as when the reader reloads it or the server fails. */
    private class VanishingAdapter : FakeGalleryAdapter(SIZE) {
        /** [GalleryProvider.STATE_WAIT] or [GalleryProvider.STATE_ERROR] once the pages are gone. */
        var state = SIZE
        private var asked = 0

        override fun size(): Int {
            // A scroll that never ends asks on every pass: fail instead of spinning.
            if (state != SIZE && ++asked > MAX_ASKS) throw AssertionError("the scroll never ended")
            return state
        }

        override fun getError(): String? = if (state == GalleryProvider.STATE_ERROR) "no pages" else null
    }

    private fun dragBackWhileThePagesGoAway(state: Int) {
        val adapter = VanishingAdapter()
        pageHeight = TALL
        harness = GalleryViewHarness(GalleryView.LAYOUT_TOP_TO_BOTTOM, 3, adapter, listener) {
            setPageMinHeight(TALL)
            setScrollInterval(GAP)
        }
        harness.attach(WIDTH, HEIGHT)
        assertEquals(topOf(3), position())

        // Gone between two frames; the drag back needs pages above the ones laid out.
        adapter.state = state
        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        harness.render { view.onScroll(0f, -DRAG, 0f, -DRAG, WIDTH / 2f, HEIGHT / 2f) }
        view.onUp()

        assertNull("no page is laid out while there is no book", view.findPageByIndex(3))

        adapter.state = SIZE
        harness.render { view.requestFill() }
        assertNotNull("the strip is back when the pages are", view.findPageByIndex(3))
    }

    @Test(timeout = 30_000)
    fun `a drag back ends when the book goes back to loading under it`() {
        dragBackWhileThePagesGoAway(GalleryProvider.STATE_WAIT)
    }

    @Test(timeout = 30_000)
    fun `a drag back ends when the book fails under it`() {
        dragBackWhileThePagesGoAway(GalleryProvider.STATE_ERROR)
    }

    private companion object {
        const val MAX_ASKS = 1000
        const val SIZE = 6
        const val WIDTH = 1080
        const val HEIGHT = 2400
        const val GAP = 24

        // Taller and shorter than the screen.
        const val TALL = 3000
        const val SHORT = 1000
        const val LEFT_ZONE_X = WIDTH / 6f
        const val RIGHT_ZONE_X = WIDTH / 6f * 5f

        // More than two screens: past the strip kept laid out around the screen.
        const val DRAG = 6500f
        const val MAX_PRESSES = 40

        // 6000 rows each way from page 2: over the top of pages 3 and 4, back over 2 and 1.
        const val STEP = 50f
        const val STEPS = 120
    }
}
