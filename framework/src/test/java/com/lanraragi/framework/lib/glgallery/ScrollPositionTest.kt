package com.lanraragi.framework.lib.glgallery

import com.lanraragi.framework.lib.glview.util.GalleryUtils
import com.lanraragi.framework.lib.glview.view.GLView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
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

    private class FakeAdapter : GalleryView.Adapter() {
        override fun onBind(view: GalleryPageView, index: Int) = Unit
        override fun onUnbind(view: GalleryPageView, index: Int) = Unit
        override fun getError(): String? = null
        override fun size(): Int = 40
    }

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
        val view = GalleryView.Builder(RuntimeEnvironment.getApplication(), FakeAdapter()).build()
        assertEquals(ScrollPosition.NONE, view.currentScrollPosition)
    }

    @Test
    fun `a rendered frame publishes the page on screen`() {
        GalleryUtils.setRenderThread()
        val view = GalleryView.Builder(RuntimeEnvironment.getApplication(), FakeAdapter())
            .setLayoutMode(GalleryView.LAYOUT_TOP_TO_BOTTOM)
            .setStartPage(START)
            .build()
        view.onAttachToRootInternal()
        view.measure(
            GLView.MeasureSpec.makeMeasureSpec(WIDTH, GLView.MeasureSpec.EXACTLY),
            GLView.MeasureSpec.makeMeasureSpec(HEIGHT, GLView.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, WIDTH, HEIGHT)
        view.render(NoOpCanvas())

        assertEquals(ScrollPosition(START, 0f), view.currentScrollPosition)
    }

    @Test
    fun `a frame scrolled into a page publishes that page with its fraction`() {
        GalleryUtils.setRenderThread()
        val view = GalleryView.Builder(RuntimeEnvironment.getApplication(), FakeAdapter())
            .setLayoutMode(GalleryView.LAYOUT_TOP_TO_BOTTOM)
            .setStartPage(START)
            .build()
        view.onAttachToRootInternal()
        view.measure(
            GLView.MeasureSpec.makeMeasureSpec(WIDTH, GLView.MeasureSpec.EXACTLY),
            GLView.MeasureSpec.makeMeasureSpec(HEIGHT, GLView.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, WIDTH, HEIGHT)
        view.render(NoOpCanvas())

        view.onScroll(0f, SCROLL, 0f, SCROLL, WIDTH / 2f, HEIGHT / 2f)
        view.render(NoOpCanvas())

        val position = view.currentScrollPosition
        assertEquals(START, position.page)
        assertTrue("fraction ${position.fraction}", position.fraction > 0f && position.fraction < 1f)
    }

    private companion object {
        const val START = 12
        const val WIDTH = 1080
        const val HEIGHT = 2400
        const val SCROLL = 100f
    }
}
