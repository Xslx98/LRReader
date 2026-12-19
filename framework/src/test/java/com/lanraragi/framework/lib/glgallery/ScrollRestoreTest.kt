package com.lanraragi.framework.lib.glgallery

import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.view.GLRootView
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Reopening a long-strip book where it was left: the reader saves the page
 * and how far into it the screen's top edge was
 * ([GalleryView.currentScrollPosition]) and restores both with
 * [GalleryView.setCurrentPageScrollFraction]. The page's height is only
 * known once its image is shown, so the restore waits for it.
 *
 * A shown page is [PAGE_HEIGHT] tall, taller than the screen, so a fraction
 * taken of the screen's height would land on another row.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ScrollRestoreTest {

    @get:Rule
    val renderThread = RenderThreadRule()

    private lateinit var adapter: SimpleAdapter
    private lateinit var harness: GalleryViewHarness
    private val view get() = harness.view

    private fun open(startPage: Int = 0) {
        adapter = SimpleAdapter(GLRootView(RuntimeEnvironment.getApplication()), StubGalleryProvider(SIZE))
        harness = GalleryViewHarness(GalleryView.LAYOUT_TOP_TO_BOTTOM, startPage, adapter)
        harness.attach(WIDTH, HEIGHT)
    }

    /** The page's image arrives, as from the decoder. */
    private fun show(page: Int) {
        harness.render { adapter.onPageSucceed(page, ImageWrapper(pageImage(IMAGE_WIDTH, IMAGE_HEIGHT))) }
        assertEquals("height of shown page $page", PAGE_HEIGHT, view.findPageByIndex(page)?.height)
    }

    private fun topOf(page: Int): Int? = view.findPageByIndex(page)?.bounds()?.top

    @Test
    fun `a restore waits for the page's image, then puts the saved row at the top of the screen`() {
        open()

        harness.render { view.setCurrentPageScrollFraction(PAGE, 0.25f) }
        assertEquals("the page is at the top until its height is known", 0, topOf(PAGE))
        assertEquals(ScrollPosition(PAGE, 0f), view.currentScrollPosition)

        show(PAGE)
        assertEquals("a quarter of the page is above the screen", -PAGE_HEIGHT / 4, topOf(PAGE))
        assertEquals(ScrollPosition(PAGE, 0.25f), view.currentScrollPosition)
    }

    @Test
    fun `a restore to a page that shows its image applies in the same frame`() {
        open(startPage = PAGE)
        show(PAGE)

        harness.render { view.setCurrentPageScrollFraction(PAGE, 0.5f) }

        assertEquals(-PAGE_HEIGHT / 2, topOf(PAGE))
        assertEquals(ScrollPosition(PAGE, 0.5f), view.currentScrollPosition)
    }

    /** The image can arrive seconds later: by then the reader may be dragging the strip. */
    @Test
    fun `a touch before the image arrives cancels the restore`() {
        open()
        harness.render { view.setCurrentPageScrollFraction(PAGE, 0.25f) }

        harness.render { view.onDown(WIDTH / 2f, HEIGHT / 2f) }
        harness.render { view.onUp() }
        show(PAGE)

        assertEquals("the page stays where the finger found it", 0, topOf(PAGE))
    }

    @Test
    fun `a position saved in one reader restores to the same row in the next`() {
        open(startPage = PAGE)
        show(PAGE)
        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        harness.render { view.onScroll(0f, SCROLLED, 0f, SCROLLED, WIDTH / 2f, HEIGHT / 2f) }
        view.onUp()
        harness.render()
        assertEquals(-SCROLLED.toInt(), topOf(PAGE))
        val saved = view.currentScrollPosition
        assertEquals(ScrollPosition(PAGE, SCROLLED / PAGE_HEIGHT), saved)

        open()
        harness.render { view.setCurrentPageScrollFraction(saved.page, saved.fraction) }
        show(PAGE)

        assertEquals(-SCROLLED.toInt(), topOf(PAGE))
        assertEquals(saved, view.currentScrollPosition)
    }

    private companion object {
        const val SIZE = 10
        const val PAGE = 3
        const val WIDTH = 1080
        const val HEIGHT = 2400

        // Shown at the strip's width: 1080 wide makes it 4320 tall.
        const val IMAGE_WIDTH = 100
        const val IMAGE_HEIGHT = 400
        const val PAGE_HEIGHT = 4320
        const val SCROLLED = 1234f
    }
}
