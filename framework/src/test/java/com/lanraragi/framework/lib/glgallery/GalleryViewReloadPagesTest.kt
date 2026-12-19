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
 * [GalleryView.reloadPages] in every layout: the pages on screen are bound
 * again, so the adapter requests them anew (a page decoded for the old
 * scale mode is otherwise kept until it scrolls away), and the reader stays
 * on the same page.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryViewReloadPagesTest(private val layoutMode: Int) {

    @get:Rule
    val renderThread = RenderThreadRule()

    private val adapter = FakeGalleryAdapter(SIZE)
    private val listener = RecordingGalleryListener()
    private lateinit var harness: GalleryViewHarness
    private val canvas get() = harness.canvas
    private val view get() = harness.view

    @Before
    fun setUp() {
        harness = GalleryViewHarness(layoutMode, START, adapter, listener)
        harness.attach(WIDTH, HEIGHT)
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
