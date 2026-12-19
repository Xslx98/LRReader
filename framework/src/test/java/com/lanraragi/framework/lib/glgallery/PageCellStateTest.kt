package com.lanraragi.framework.lib.glgallery

import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.view.GLRootView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A reader page cell shows one [PageCellState]; the adapter renders every provider event through it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageCellStateTest {

    @get:Rule
    val renderThread = RenderThreadRule()

    private lateinit var adapter: SimpleAdapter
    private lateinit var view: GalleryView

    @Before
    fun setUp() {
        adapter = SimpleAdapter(GLRootView(RuntimeEnvironment.getApplication()), StubGalleryProvider(5))
        val harness = GalleryViewHarness(GalleryView.LAYOUT_LEFT_TO_RIGHT, adapter = adapter)
        view = harness.view
        harness.attach(WIDTH, HEIGHT)
    }

    private fun cell(index: Int = 0): GalleryPageView = view.findPageByIndex(index)!!

    private fun image(): ImageWrapper = ImageWrapper(pageImage(4, 6))

    @Test
    fun `a fresh cell waits and shows no error text to tap`() {
        val fresh = view.obtainPage()

        assertEquals(PageCellState.Wait, fresh.state)
        assertFalse(fresh.isError)
        assertFalse(fresh.isLoaded)
    }

    @Test
    fun `a bound page waits, then shows progress, then its image`() {
        assertEquals(PageCellState.Wait, cell().state)

        adapter.onPagePercent(0, 0.5f)
        assertEquals(0.5f, (cell().state as PageCellState.Progress).fraction, 0f)

        adapter.onPageSucceed(0, image())
        assertEquals(PageCellState.Loaded, cell().state)
        assertTrue(cell().isLoaded)
    }

    @Test
    fun `a failure shows its message as error text, a failure without one shows none`() {
        adapter.onPageFailed(0, "Failed to load")
        assertEquals("Failed to load", (cell().state as PageCellState.Error).message)
        assertTrue(cell().isError)

        adapter.onPageFailed(1, null)
        assertNull((cell(1).state as PageCellState.Error).message)
        assertFalse(cell(1).isError)
    }

    @Test
    fun `a wait or percent for a page that shows its image keeps the image`() {
        adapter.onPageSucceed(0, image())

        adapter.onPageWait(0)
        adapter.onPagePercent(0, 0.2f)

        assertEquals(PageCellState.Loaded, cell().state)
    }

    /** The page menu's Refresh re-requests a shown page; when that fails the user must see it (and can retry). */
    @Test
    fun `a failed refresh of a shown page replaces the image with the error`() {
        adapter.onPageSucceed(0, image())

        adapter.onPageFailed(0, "Failed to load")

        assertEquals("Failed to load", (cell().state as PageCellState.Error).message)
        assertTrue(cell().isError)
    }

    @Test
    fun `a failed page can still load`() {
        adapter.onPageFailed(0, "Failed to load")
        adapter.onPageSucceed(0, image())

        assertEquals(PageCellState.Loaded, cell().state)
        assertFalse(cell().isError)
    }

    @Test
    fun `an unbound cell is reset to waiting`() {
        val page = cell()
        adapter.onPageSucceed(0, image())
        adapter.unbind(page)

        assertEquals(PageCellState.Wait, page.state)
    }

    private companion object {
        const val WIDTH = 1000
        const val HEIGHT = 1600
    }
}
