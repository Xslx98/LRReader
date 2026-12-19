package com.lanraragi.framework.lib.glgallery

import com.lanraragi.framework.lib.glview.view.GLRootView
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A page that failed to load shows its error in the middle of the page, and
 * a tap on it asks for the page again ([GalleryView.Listener.onTapErrorText])
 * instead of showing the slider, as a tap there otherwise does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageErrorTapTest {

    @get:Rule
    val renderThread = RenderThreadRule()

    private val listener = RecordingGalleryListener()
    private lateinit var adapter: SimpleAdapter
    private lateinit var harness: GalleryViewHarness

    @Before
    fun setUp() {
        adapter = SimpleAdapter(GLRootView(RuntimeEnvironment.getApplication()), StubGalleryProvider(SIZE))
        harness = GalleryViewHarness(GalleryView.LAYOUT_LEFT_TO_RIGHT, PAGE, adapter, listener)
        harness.attach(WIDTH, HEIGHT)
    }

    private fun tapMiddle() = harness.render { harness.view.onSingleTapConfirmed(WIDTH / 2f, HEIGHT / 2f) }

    @Test
    fun `a tap on a failed page's error text asks for that page again`() {
        harness.render { adapter.onPageFailed(PAGE, "Failed to load") }

        tapMiddle()

        assertEquals(PAGE, listener.tappedError)
        assertEquals("the slider stays as it is", 0, listener.sliderTaps)
    }

    @Test
    fun `a tap in the middle of a page without error text shows the slider`() {
        tapMiddle()
        // A failure without a message shows no text to tap.
        harness.render { adapter.onPageFailed(PAGE, null) }
        tapMiddle()

        assertEquals(GalleryPageView.INVALID_INDEX, listener.tappedError)
        assertEquals(2, listener.sliderTaps)
    }

    private companion object {
        const val SIZE = 5
        const val PAGE = 2
        const val WIDTH = 1080
        const val HEIGHT = 2400
    }
}
