package com.lanraragi.framework.lib.glgallery

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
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

    @get:Rule
    val renderThread = RenderThreadRule()

    /** Every report in order, as "landed first-last #token", "spread first-last" or "index i". */
    private class RecordingListener : RecordingGalleryListener() {
        val events = mutableListOf<String>()
        val moves = mutableListOf<Int>()
        val ends = mutableListOf<Boolean>()
        override fun onReadingMovement(index: Int, fraction: Float, atEnd: Boolean) {
            ends += atEnd
            moves += index
        }
        override fun onJumpLanded(first: Int, last: Int, token: Int) {
            events += "landed $first-$last #$token"
        }
        override fun onUpdateCurrentSpread(first: Int, last: Int) {
            events += "spread $first-$last"
        }
        override fun onUpdateCurrentIndex(index: Int) {
            events += "index $index"
        }
    }

    private val listener = RecordingListener()
    private lateinit var harness: GalleryViewHarness
    private val canvas get() = harness.canvas
    private val view get() = harness.view

    @Before
    fun setUp() {
        harness = GalleryViewHarness(layoutMode, START, FakeGalleryAdapter(SIZE), listener)
    }

    private fun attach() = harness.attach(WIDTH, HEIGHT)

    private fun attachedAtStart() {
        attach()
        assertEquals(listOf("index $START"), listener.events)
        listener.events.clear()
    }

    @Test
    fun finalViewportCompletesEvenWhenItStartsBeforeTheLastPage() {
        attach()
        view.setSpreadMode(GalleryView.SPREAD_ALWAYS)
        view.setSpreadPairing(false, false, GalleryView.PARITY_UNKNOWN)
        view.render(canvas)
        view.jumpToPage(SIZE - 1, 1)
        view.render(canvas)
        assertEquals(true, listener.ends.last())
        view.jumpToPage(START, 2)
        view.render(canvas)
        assertEquals(false, listener.ends.last())
        view.setScrollInterval(19)
        view.setPagerInterval(19)
        view.render(canvas)
        assertEquals(true, view.restoringPosition)
    }

    @Test
    fun onlyActualNavigationMovesTheReadingCursor() {
        attachedAtStart()
        assertEquals(emptyList<Int>(), listener.moves)
        view.jumpToPage(START, 2)
        view.render(canvas)
        assertEquals(emptyList<Int>(), listener.moves)
        view.jumpToPage(TARGET, 3)
        view.render(canvas)
        assertEquals(listOf(TARGET), listener.moves)
        view.setCurrentPage(START)
        view.render(canvas)
        assertEquals(listOf(TARGET), listener.moves)
        view.jumpToPage(TARGET, 4)
        view.render(canvas)
        view.jumpToPage(START, 5)
        view.render(canvas)
        assertEquals(listOf(TARGET, TARGET, START), listener.moves)
    }

    @Test
    fun `a restore after a real jump cannot inherit its progress permission`() {
        attachedAtStart()
        view.jumpToPage(TARGET, 3)
        view.render(canvas)
        assertEquals(false, view.restoringPosition)
        view.setCurrentPage(START)
        view.render(canvas)
        assertEquals(true, view.restoringPosition)
        view.jumpToPage(TARGET, 4)
        view.render(canvas)
        view.layoutMode = if (layoutMode == GalleryView.LAYOUT_LEFT_TO_RIGHT) {
            GalleryView.LAYOUT_RIGHT_TO_LEFT
        } else GalleryView.LAYOUT_LEFT_TO_RIGHT
        view.render(canvas)
        assertEquals(true, view.restoringPosition)
        view.jumpToPage(START, 5)
        view.render(canvas)
        assertEquals(false, view.restoringPosition)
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

        assertEquals(listOf("landed ${TARGET + 2}-${TARGET + 2} #2", "index ${TARGET + 2}"), listener.events)
    }

    @Test
    fun `two jumps to nearby pages in one frame land on the second`() {
        attachedAtStart()

        // Both targets are laid out already: the second must not add to the first.
        view.jumpToPage(START + 1, 1)
        view.jumpToPage(START + 2, 2)
        view.render(canvas)

        assertEquals(listOf("landed ${START + 2}-${START + 2} #2", "index ${START + 2}"), listener.events)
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
