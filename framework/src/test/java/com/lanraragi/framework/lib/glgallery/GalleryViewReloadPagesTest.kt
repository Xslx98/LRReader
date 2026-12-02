package com.lanraragi.framework.lib.glgallery

import com.lanraragi.framework.lib.glview.util.GalleryUtils
import com.lanraragi.framework.lib.glview.view.GLView
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * [GalleryView.reloadPages] in every layout: the pages on screen are bound
 * again, so the adapter requests them anew (a page decoded for the old
 * scale mode is otherwise kept until it scrolls away), and the reader stays
 * on the same page.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryViewReloadPagesTest(private val layoutMode: Int) {

    private class FakeAdapter : GalleryView.Adapter() {
        val bound = mutableMapOf<GalleryPageView, Int>()
        val binds = mutableMapOf<Int, Int>()
        override fun onBind(view: GalleryPageView, index: Int) {
            bound[view] = index
            binds[index] = (binds[index] ?: 0) + 1
        }
        override fun onUnbind(view: GalleryPageView, index: Int) {
            bound -= view
        }
        override fun getError(): String? = null
        override fun size(): Int = SIZE
    }

    private class RecordingListener : GalleryView.Listener {
        var currentIndex = GalleryPageView.INVALID_INDEX
        override fun onUpdateCurrentIndex(index: Int) {
            currentIndex = index
        }
        override fun onTapSliderArea() {}
        override fun onTapMenuArea() {}
        override fun onTapErrorText(index: Int) {}
        override fun onLongPressPage(index: Int, shown: PageShown?) {}
        override fun onPageTransformsChanged() {}
        override fun onAutoTransferDone() {}
    }

    private val canvas = NoOpCanvas()
    private val adapter = FakeAdapter()
    private val listener = RecordingListener()
    private lateinit var view: GalleryView

    @Before
    fun setUp() {
        // The test thread plays both the UI thread and the GL render thread.
        GalleryUtils.setRenderThread()
        view = GalleryView.Builder(RuntimeEnvironment.getApplication(), adapter)
            .setListener(listener)
            .setLayoutMode(layoutMode)
            .setStartPage(START)
            .build()
        view.onAttachToRootInternal()
        view.measure(
            GLView.MeasureSpec.makeMeasureSpec(WIDTH, GLView.MeasureSpec.EXACTLY),
            GLView.MeasureSpec.makeMeasureSpec(HEIGHT, GLView.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, WIDTH, HEIGHT)
        view.render(canvas)
    }

    @Test
    fun `reload binds the pages on screen again and keeps the current page`() {
        val shown = adapter.bound.values.toSet()
        assertEquals("opens on the start page", START, listener.currentIndex)

        view.reloadPages()
        view.render(canvas)

        assertEquals("current page", START, listener.currentIndex)
        assertEquals("the same pages are bound", shown, adapter.bound.values.toSet())
        for (index in shown) {
            assertEquals("page $index bound again", 2, adapter.binds[index])
        }
    }

    companion object {
        private const val SIZE = 40
        private const val START = 6
        private const val WIDTH = 1080
        private const val HEIGHT = 2400

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "layoutMode={0}")
        fun data(): List<Array<Any>> = listOf(
            arrayOf(GalleryView.LAYOUT_RIGHT_TO_LEFT),
            arrayOf(GalleryView.LAYOUT_LEFT_TO_RIGHT),
            arrayOf(GalleryView.LAYOUT_TOP_TO_BOTTOM),
        )
    }
}
