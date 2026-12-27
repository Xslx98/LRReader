package com.lanraragi.framework.lib.glgallery

import android.content.ComponentCallbacks2
import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.framework.util.MemoryTrim
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The reader's decoded-page cache gives pages back when it is full and when
 * the system asks for memory, but never the image of a page on screen: the
 * page view holds its own reference, and the image is recycled only when both
 * the cache and the screen have let go of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class GalleryProviderCacheTest {

    /** Stands in for the reader's adapter: takes a reference for each page in [onScreen], as a page view does. */
    private class Screen : GalleryProvider.Listener {
        val onScreen = mutableSetOf<Int>()
        val shown = mutableMapOf<Int, ImageWrapper>()
        override fun onDataChanged() = Unit
        override fun onPageWait(index: Int) = Unit
        override fun onPagePercent(index: Int, percent: Float) = Unit
        override fun onPageSucceed(index: Int, image: ImageWrapper) {
            if (index in onScreen && image.obtain()) shown[index] = image
        }
        override fun onPageFailed(index: Int, error: String?) = Unit
        override fun onDataChanged(index: Int) = Unit

        /** The page scrolls away: its view lets go of the image. */
        fun leave(index: Int) {
            onScreen -= index
            shown.remove(index)?.release()
        }
    }

    private val screen = Screen()
    private val images = mutableMapOf<Int, Image>()
    private lateinit var provider: StubGalleryProvider

    /** A cache with room for [pages] pages. */
    private fun open(pages: Int) = openBytes(pages * PAGE_BYTES)

    private fun openBytes(bytes: Int) {
        provider = StubGalleryProvider(SIZE, cacheMaxBytes = bytes)
        provider.setListener(screen)
        // The render thread's idle listeners run at once on the test thread.
        provider.setGLRoot(immediateGlRoot())
        provider.start()
    }

    @After
    fun tearDown() {
        provider.stop()
    }

    private fun decoded(index: Int, width: Int = SIDE, height: Int = SIDE) {
        val image = pageImage(width, height)
        assertEquals(width * height * 4, image.byteCount)
        images[index] = image
        assertTrue(provider.notifyPageSucceed(index, image))
    }

    private fun recycled(): Set<Int> = images.filterValues { it.isRecycled }.keys

    /** Whether the cache still serves [index]: a request for it needs no new decode. */
    private fun servedFromCache(index: Int): Boolean {
        provider.requested.clear()
        provider.request(index)
        return provider.requested.isEmpty()
    }

    @Test
    fun `a long read retains three spreads in recency order without recycling a live view`() {
        open(pages = 4096)
        screen.onScreen += 1
        for (index in 0..5) decoded(index, 800, 1200)
        assertTrue(servedFromCache(0))
        assertTrue(provider.notifyPageSucceed(6, pageImage(800, 1200)))
        assertFalse(provider.hasCache(1))
        assertTrue(recycled().isEmpty())
        screen.leave(1)
        assertEquals(setOf(1), recycled())
        for (index in listOf(0, 2, 3, 4, 5, 6)) assertTrue(servedFromCache(index))
    }

    @Test
    fun `small pages in a continuous strip can outnumber the pager slots up to the soft budget`() {
        open(pages = 4096)
        for (index in 0 until 8) decoded(index, 512, 1024)
        assertTrue(recycled().isEmpty())
        assertTrue(provider.notifyPageSucceed(8, pageImage(512, 1024)))
        assertEquals(setOf(0), recycled())
    }

    @Test
    fun `a large page and five ordinary pages fit together under the device ceiling`() {
        openBytes(MemoryTrim.MIN_READER_CACHE)
        decoded(0, 1024, 3072)
        for (index in 1..5) decoded(index, 800, 1200)
        assertTrue(recycled().isEmpty())
    }

    @Test
    fun `a trim releases older pages but retains the latest spread when it fits`() {
        openBytes(MemoryTrim.MAX_READER_CACHE)
        for (index in 0..3) decoded(index)
        for (index in 4..5) decoded(index, 800, 1200)
        provider.onTrimMemory(MemoryTrim.Action.TRIM)
        assertEquals((0..3).toSet(), recycled())
        assertTrue(servedFromCache(4))
        assertTrue(servedFromCache(5))
    }

    @Test
    fun `a decode burst reaches the scroll views before soft eviction`() {
        openBytes(MemoryTrim.MIN_READER_CACHE)
        val gl = QueuedGlRoot()
        provider.setGLRoot(gl.root)
        screen.onScreen += 0..7
        for (index in 0..7) decoded(index, 1080, 700)
        gl.runIdle()
        assertEquals(screen.onScreen, screen.shown.keys)
        assertFalse(provider.hasCache(0))
        for (index in 0..7) screen.leave(index)
        assertEquals(setOf(0, 1), recycled())
    }

    @Test
    fun `queued delivery does not override the hard budget or retain pages after stop`() {
        open(pages = 2)
        val gl = QueuedGlRoot()
        provider.setGLRoot(gl.root)
        for (index in 0..2) decoded(index)
        assertEquals(setOf(0), recycled())
        provider.stop()
        assertEquals(setOf(0, 1, 2), recycled())
        gl.runIdle()
        assertFalse(provider.hasCache(2))
    }

    @Test
    fun `a full cache recycles the oldest page that is off screen`() {
        open(pages = 2)
        decoded(0)
        decoded(1)
        assertEquals(emptySet<Int>(), recycled())

        decoded(2)

        assertEquals(setOf(0), recycled())
    }

    @Test
    fun `a page on screen keeps its image when the cache drops it, until it leaves the screen`() {
        open(pages = 2)
        screen.onScreen += 0
        decoded(0)

        decoded(1)
        decoded(2)

        assertEquals("page 0 is still drawn from its image", emptySet<Int>(), recycled())
        assertFalse("but the cache no longer has it", servedFromCache(0))

        screen.leave(0)
        assertTrue("nobody holds page 0 now", 0 in recycled())
    }

    @Test
    fun `a page in the cache keeps its image after it leaves the screen`() {
        open(pages = 2)
        screen.onScreen += 0
        decoded(0)

        screen.leave(0)

        assertEquals(emptySet<Int>(), recycled())
        assertTrue(servedFromCache(0))
    }

    @Test
    fun `under memory pressure in the background the cache keeps its most recent quarter`() {
        open(pages = 8)
        for (index in 0 until 8) decoded(index)

        MemoryTrim.dispatch(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

        assertEquals((0..5).toSet(), recycled())
        assertTrue(servedFromCache(6))
        assertTrue(servedFromCache(7))
    }

    @Test
    fun `about to be killed the cache drops every page but the one on screen stays drawn`() {
        open(pages = 8)
        screen.onScreen += 3
        for (index in 0 until 8) decoded(index)

        MemoryTrim.dispatch(ComponentCallbacks2.TRIM_MEMORY_COMPLETE)

        assertEquals((0 until 8).toSet() - 3, recycled())
        assertFalse(servedFromCache(3))
    }

    @Test
    fun `a moderate warning while running drops nothing`() {
        open(pages = 8)
        for (index in 0 until 8) decoded(index)

        MemoryTrim.dispatch(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE)

        assertEquals(emptySet<Int>(), recycled())
    }

    private companion object {
        const val SIZE = 10
        const val SIDE = 100
        const val PAGE_BYTES = SIDE * SIDE * 4
    }
}
