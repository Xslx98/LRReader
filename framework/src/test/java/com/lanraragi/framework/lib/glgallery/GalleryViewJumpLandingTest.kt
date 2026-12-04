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
 * [GalleryView.jumpToPage] answers every jump once with where it landed,
 * also when the page on screen did not change, and before that frame's
 * page reports: the reader's way-back button tells its landing from a page
 * turn by it (#199).
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryViewJumpLandingTest(private val layoutMode: Int) {

    private class FakeAdapter : GalleryView.Adapter() {
        override fun onBind(view: GalleryPageView, index: Int) = Unit
        override fun onUnbind(view: GalleryPageView, index: Int) = Unit
        override fun getError(): String? = null
        override fun size(): Int = SIZE
    }

    /** Every report in order, as "landed first-last #token", "spread first-last" or "index i". */
    private class RecordingListener : GalleryView.Listener {
        val events = mutableListOf<String>()
        override fun onJumpLanded(first: Int, last: Int, token: Int) {
            events += "landed $first-$last #$token"
        }
        override fun onUpdateCurrentSpread(first: Int, last: Int) {
            events += "spread $first-$last"
        }
        override fun onUpdateCurrentIndex(index: Int) {
            events += "index $index"
        }
        override fun onTapSliderArea() {}
        override fun onTapMenuArea() {}
        override fun onTapErrorText(index: Int) {}
        override fun onLongPressPage(index: Int, shown: PageShown?) {}
        override fun onPageTransformsChanged() {}
        override fun onAutoTransferDone() {}
    }

    private val canvas = NoOpCanvas()
    private val listener = RecordingListener()
    private lateinit var view: GalleryView

    @Before
    fun setUp() {
        // The test thread plays both the UI thread and the GL render thread.
        GalleryUtils.setRenderThread()
        view = GalleryView.Builder(RuntimeEnvironment.getApplication(), FakeAdapter())
            .setListener(listener)
            .setLayoutMode(layoutMode)
            .setStartPage(START)
            .build()
    }

    private fun attach() {
        view.onAttachToRootInternal()
        view.measure(
            GLView.MeasureSpec.makeMeasureSpec(WIDTH, GLView.MeasureSpec.EXACTLY),
            GLView.MeasureSpec.makeMeasureSpec(HEIGHT, GLView.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, WIDTH, HEIGHT)
        view.render(canvas)
    }

    private fun attachedAtStart() {
        attach()
        assertEquals(listOf("index $START"), listener.events)
        listener.events.clear()
    }

    @Test
    fun `a jump to the page on screen still reports its landing`() {
        attachedAtStart()

        view.jumpToPage(START, 7)
        view.render(canvas)

        assertEquals(listOf("landed $START-$START #7"), listener.events)
    }

    @Test
    fun `a far jump reports its landing before the page change`() {
        attachedAtStart()

        view.jumpToPage(TARGET, 3)
        view.render(canvas)
        view.render(canvas)

        assertEquals(listOf("landed $TARGET-$TARGET #3", "index $TARGET"), listener.events)
    }

    @Test
    fun `a jump posted before attach lands after it`() {
        view.jumpToPage(TARGET, 5)
        attach()
        view.render(canvas)

        assertEquals(listOf("landed $TARGET-$TARGET #5", "index $TARGET"), listener.events)
    }

    @Test
    fun `a newer jump replaces one not landed yet`() {
        attachedAtStart()

        view.jumpToPage(TARGET, 1)
        view.jumpToPage(TARGET + 2, 2)
        view.render(canvas)

        assertEquals("landed ${TARGET + 2}-${TARGET + 2} #2", listener.events.first())
    }

    @Test
    fun `two jumps to nearby pages in one frame land on the second`() {
        attachedAtStart()

        // Both targets are laid out already: the second must not add to the first.
        view.jumpToPage(START + 1, 1)
        view.jumpToPage(START + 2, 2)
        view.render(canvas)

        assertEquals("landed ${START + 2}-${START + 2} #2", listener.events.first())
    }

    @Test
    fun `a plain page change reports no landing`() {
        attachedAtStart()

        view.setCurrentPage(TARGET)
        view.render(canvas)

        assertEquals(listOf("index $TARGET"), listener.events)
    }

    companion object {
        private const val SIZE = 40
        private const val START = 6
        private const val TARGET = 20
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
