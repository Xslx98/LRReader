package com.lanraragi.framework.lib.glgallery

import android.graphics.Bitmap
import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.view.GLRoot
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.framework.lib.image.PageFit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.reflect.Proxy

/**
 * Two-page spreads stored sideways (plan-straighten-sideways-spreads-2026-12):
 * which pages the provider recognises from their sizes, the turn each page
 * gets, what the reader asks for a page, and the decode a turned page needs.
 * Sizes are the ones measured in the owner's books: spreads 4199x3000, the
 * same spreads stored sideways 3000x4199, single pages 1750x2500.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryProviderSidewaysTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class TestProvider : GalleryProvider(cacheMaxBytes = 64 * 1024 * 1024) {
        val requested = mutableListOf<Int>()
        val breaks = HashSet<Int>()
        override fun size(): Int = 300
        override fun onRequest(index: Int) {
            requested += index
        }
        override fun onForceRequest(index: Int) = Unit
        override fun onCancelRequest(index: Int) = Unit
        override fun getError(): String? = null
        override fun isPairBreak(index: Int): Boolean = index in breaks

        fun header(index: Int, width: Int, height: Int) = recordPageBounds(index, width, height)

        fun remap() = forgetPageAspects()

        val generation: Int get() = pageGeneration
    }

    private class CountingListener : GalleryProvider.Listener {
        var sizesChanged = 0
        val sizesAtSuccess = mutableListOf<Int>()
        override fun onDataChanged() = Unit
        override fun onPageWait(index: Int) = Unit
        override fun onPagePercent(index: Int, percent: Float) = Unit
        override fun onPageSucceed(index: Int, image: ImageWrapper) {
            sizesAtSuccess += sizesChanged
        }
        override fun onPageFailed(index: Int, error: String?) = Unit
        override fun onDataChanged(index: Int) = Unit
        override fun onPageSizesChanged() {
            sizesChanged++
        }
    }

    /** GLRoot that keeps idle listeners until [runIdle], like a render thread that has not run yet. */
    private class QueuedGlRoot {
        val queued = mutableListOf<GLRoot.OnGLIdleListener>()
        val root: GLRoot = Proxy.newProxyInstance(GLRoot::class.java.classLoader, arrayOf(GLRoot::class.java)) { _, method, args ->
            if (method.name == "addOnGLIdleListener") queued += args!![0] as GLRoot.OnGLIdleListener
            null
        } as GLRoot

        fun runIdle() {
            val now = queued.toList()
            queued.clear()
            now.forEach { it.onGLIdle(null, false) }
        }
    }

    private val provider = TestProvider()

    @Before
    fun setUp() {
        Image.screenWidth = 108
        Image.screenHeight = 240
        Image.pageFitSource = { PageFit.FIT }
        Image.splitWideSource = { true }
        provider.setStraightenSideways(true)
    }

    @After
    fun tearDown() {
        Image.screenWidth = 0
        Image.screenHeight = 0
        Image.pageFitSource = { PageFit.FIT }
        Image.splitWideSource = { false }
    }

    /** Pages [from] until [to] get [width] x [height] from their headers. */
    private fun headers(from: Int, to: Int, width: Int, height: Int) {
        for (p in from until to) provider.header(p, width, height)
    }

    @Test
    fun `a spread stored sideways is recognised among upright spreads, a single page is not`() {
        headers(0, 1, 1750, 2500) // cover
        headers(1, 90, 4199, 3000)
        headers(90, 95, 3000, 4199)
        headers(95, 100, 1750, 2500)
        provider.header(100, 983, 2500) // spine

        for (p in 90 until 95) assertTrue("page $p", provider.isSidewaysSpread(p))
        for (p in listOf(0, 1, 95, 99, 100)) assertFalse("page $p", provider.isSidewaysSpread(p))
        assertEquals(PageRotation.ROTATION_270, provider.pageRotation(92))
        assertEquals(PageRotation.ROTATION_0, provider.pageRotation(1))
        assertEquals(PageRotation.ROTATION_0, provider.pageRotation(96))
    }

    @Test
    fun `one landscape insert never turns a portrait book`() {
        // The bare "matches any wide page" rule turned every page of this book.
        headers(0, 40, 1750, 2500)
        provider.header(40, 2500, 1750)

        for (p in 0 until 40) assertFalse("page $p", provider.isSidewaysSpread(p))
    }

    @Test
    fun `more matching wide pages than portrait pages of the size are needed`() {
        provider.header(0, 4199, 3000)
        provider.header(1, 3000, 4199)
        assertFalse("one wide page against the page itself", provider.isSidewaysSpread(1))

        provider.header(2, 4199, 3000)
        assertTrue(provider.isSidewaysSpread(1))

        // Two more pages of its size: three portrait against two wide.
        headers(3, 5, 3000, 4199)
        assertFalse(provider.isSidewaysSpread(1))
    }

    @Test
    fun `sizes match within 3 percent on each side`() {
        headers(0, 3, 4000, 3000)
        // 2.9% off on each side: still the same spread.
        provider.header(10, 2913, 3884)
        assertTrue(provider.isSidewaysSpread(10))
        // 3.5% off on the long side: another size.
        provider.header(11, 3000, 3860)
        assertFalse(provider.isSidewaysSpread(11))
    }

    @Test
    fun `a tank member's pages never match another member's`() {
        // Member A (0..9) holds the upright spreads; member B starts at 10.
        provider.breaks += 10
        headers(0, 10, 4199, 3000)
        provider.header(10, 3000, 4199)
        assertFalse(provider.isSidewaysSpread(10))

        headers(11, 13, 4199, 3000)
        assertTrue("its own member's spreads count", provider.isSidewaysSpread(10))
    }

    @Test
    fun `a page asked for before any size near it is bounded by the breaks before it`() {
        // Member A (0..9) holds upright spreads; member B starts at 100, past
        // every size kept so far, and its page 120 is decoded first.
        provider.breaks += 100
        headers(0, 10, 4199, 3000)
        assertFalse("member A's spreads are not page 120's book", provider.turnsForDecode(120, 3000, 4199))
    }

    @Test
    fun `nothing turns while straightening is off`() {
        headers(0, 3, 4199, 3000)
        provider.header(3, 3000, 4199)
        provider.setPageOrientation(5, PageRotation.ROTATION_90, unsplit = false)
        provider.setStraightenSideways(false)

        assertEquals(PageRotation.ROTATION_0, provider.pageRotation(3))
        assertEquals("the reader's turn waits for the switch", PageRotation.ROTATION_0, provider.pageRotation(5))
        assertFalse(provider.turnsForDecode(3, 3000, 4199))
    }

    @Test
    fun `the decoded size wins over a later header read`() {
        headers(0, 3, 160, 100)
        assertTrue(provider.notifyPageSucceed(3, readerPage(100, 160, provider.sidewaysPredicate(3))))
        // A header read ignoring an EXIF turn says the page is wide.
        provider.header(3, 160, 100)
        assertEquals(100f / 160f, provider.pageAspect(3), 1e-4f)
        assertTrue(provider.isSidewaysSpread(3))
    }

    @Test
    fun `turning by hand goes from the page as shown, and back to the automatic turn forgets it`() {
        headers(0, 3, 4199, 3000)
        provider.header(3, 3000, 4199)
        val told = mutableListOf<String>()
        provider.orientationListener = GalleryProvider.OrientationListener { index, rotation, unsplit ->
            told += "$index:$rotation:$unsplit"
        }
        provider.togglePageSplit(3)
        assertTrue(provider.isUnsplitPage(3))

        // Shown at 270: clockwise gives 0, kept as the reader's own (not "none").
        provider.rotatePage(3, PageRotation.ROTATION_90)
        assertEquals(PageRotation.ROTATION_0, provider.pageRotation(3))
        assertEquals(PageRotation.ROTATION_0, provider.userRotation(3))
        assertFalse("a turn shows the page split again", provider.isUnsplitPage(3))
        provider.rotatePage(3, PageRotation.ROTATION_90)
        assertEquals(PageRotation.ROTATION_90, provider.pageRotation(3))
        // Two counter-clockwise turns reach 270 again: the automatic turn.
        provider.rotatePage(3, -PageRotation.ROTATION_90)
        provider.rotatePage(3, -PageRotation.ROTATION_90)
        assertEquals(PageRotation.ROTATION_270, provider.pageRotation(3))
        assertEquals(GalleryProvider.ROTATION_UNSET, provider.userRotation(3))

        assertEquals(
            listOf("3:-1:true", "3:0:false", "3:90:false", "3:0:false", "3:-1:false"),
            told,
        )
    }

    @Test
    fun `showing a page whole keeps its turn, and any page can be turned by hand`() {
        provider.header(7, 1750, 2500)
        provider.rotatePage(7, PageRotation.ROTATION_90)
        provider.togglePageSplit(7)
        assertEquals(PageRotation.ROTATION_90, provider.pageRotation(7))
        assertTrue(provider.isUnsplitPage(7))
    }

    @Test
    fun `a remap forgets what the reader asked, a restore tells no listener`() {
        var told = 0
        provider.orientationListener = GalleryProvider.OrientationListener { _, _, _ -> told++ }
        provider.setPageOrientation(4, PageRotation.ROTATION_180, unsplit = true)
        assertEquals(PageRotation.ROTATION_180, provider.userRotation(4))
        assertTrue(provider.isUnsplitPage(4))
        assertEquals(0, told)

        provider.remap()
        assertEquals(GalleryProvider.ROTATION_UNSET, provider.userRotation(4))
        assertFalse(provider.isUnsplitPage(4))
    }

    @Test
    fun `a batch of decoded pages leaves the next idle slot free for texture upload`() {
        val listener = CountingListener()
        val glRoot = QueuedGlRoot()
        provider.setListener(listener)
        provider.setGLRoot(glRoot.root)
        for (page in 0..1) assertTrue(provider.notifyPageSucceed(page, readerPage(100, 160)))
        assertEquals("only the two page deliveries", 2, glRoot.queued.size)
        glRoot.runIdle()
        assertEquals(listOf(1, 1), listener.sizesAtSuccess)

        assertTrue(provider.notifyPageSucceed(2, readerPage(100, 160)))
        glRoot.runIdle()
        assertEquals(listOf(1, 1, 2), listener.sizesAtSuccess)
    }

    @Test
    fun `split off keeps sizes for later recognition without queuing a size task`() {
        val listener = CountingListener()
        val glRoot = QueuedGlRoot()
        provider.setListener(listener)
        provider.setGLRoot(glRoot.root)
        Image.splitWideSource = { false }
        headers(0, 3, 160, 100)
        assertTrue(provider.notifyPageSucceed(3, readerPage(100, 160)))
        assertEquals(1, glRoot.queued.size)
        glRoot.runIdle()
        assertEquals(listOf(0), listener.sizesAtSuccess)
        Image.splitWideSource = { true }
        assertTrue(provider.isSidewaysSpread(3))
    }

    @Test
    fun `size changes reach the render thread once per batch while straightening is on`() {
        val listener = CountingListener()
        val glRoot = QueuedGlRoot()
        provider.setListener(listener)
        provider.setGLRoot(glRoot.root)

        headers(0, 3, 4199, 3000)
        provider.header(3, 3000, 4199)
        assertEquals("one pending notification", 1, glRoot.queued.size)
        glRoot.runIdle()
        assertEquals(1, listener.sizesChanged)

        provider.header(3, 3000, 4199)
        assertTrue("an unchanged size tells nothing", glRoot.queued.isEmpty())

        provider.setStraightenSideways(false)
        provider.header(4, 3000, 4199)
        assertTrue(glRoot.queued.isEmpty())
    }

    @Test
    fun `a page sampled unturned before it was recognised is refused, once recognised`() {
        // 300 x 420 (a 420 x 300 spread stored sideways) on a 108 x 240 screen.
        val early = readerPage(300, 420)
        assertFalse("decoded before any spread was known", early.readerRotated)
        headers(0, 2, 420, 300)
        val listener = CountingListener()
        val glRoot = QueuedGlRoot()
        provider.setListener(listener)
        provider.setGLRoot(glRoot.root)

        assertFalse(provider.notifyPageSucceed(5, early))
        glRoot.runIdle()
        assertEquals(1, listener.sizesChanged)
        assertTrue(listener.sizesAtSuccess.isEmpty())
        assertTrue(provider.isRefusedAsUnderSampled(5, early))
        assertFalse(provider.hasCache(5))
        early.recycle()

        // Decoded again with the provider's predicate: sampled turned, published.
        val again = readerPage(300, 420, provider.sidewaysPredicate(5))
        assertTrue(again.readerRotated)
        assertTrue(provider.notifyPageSucceed(5, again))
        glRoot.runIdle()
        assertTrue(provider.hasCache(5))
    }

    @Test
    fun `a page decoded before a remap is never refused as under-sampled for the new page`() {
        val generation = provider.generation
        val early = readerPage(300, 420)
        // The pages were remapped while it decoded; the new page 5 is sideways.
        provider.remap()
        headers(0, 2, 420, 300)
        provider.header(5, 300, 420)

        assertFalse(provider.notifyPageSucceed(5, early, generation))
        assertFalse("a decode for another page: no retry", provider.isRefusedAsUnderSampled(5, early, generation))
        early.recycle()
    }

    @Test
    fun `a page sampled turned is always taken, and a turn back never decodes again`() {
        headers(0, 2, 420, 300)
        val turned = readerPage(300, 420, provider.sidewaysPredicate(5))
        assertTrue(turned.readerRotated)
        provider.setPageOrientation(5, PageRotation.ROTATION_0, unsplit = false)

        assertTrue(provider.notifyPageSucceed(5, turned))
        provider.request(5)
        assertTrue("served from the cache", provider.requested.isEmpty())
    }

    @Test
    fun `a cached page found to need its turn is decoded again on its next request`() {
        val early = readerPage(300, 420)
        assertTrue(provider.notifyPageSucceed(5, early))
        headers(0, 2, 420, 300)

        provider.request(5)
        assertEquals(listOf(5), provider.requested)
        assertFalse(provider.hasCache(5))
    }

    @Test
    fun `a turn the reader sets decides the decode, whatever the sizes say`() {
        provider.setPageOrientation(6, PageRotation.ROTATION_90, unsplit = false)
        assertTrue(provider.turnsForDecode(6, 300, 420))
        provider.setPageOrientation(6, PageRotation.ROTATION_180, unsplit = false)
        assertFalse(provider.turnsForDecode(6, 300, 420))
    }

    private fun png(width: Int, height: Int): File {
        val file = File(tmp.root, "page-${width}x$height.png")
        if (!file.exists()) {
            val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            try {
                FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                bitmap.recycle()
            }
        }
        return file
    }

    private fun readerPage(width: Int, height: Int, sideways: (Int, Int) -> Boolean = Image.NEVER_SIDEWAYS): Image {
        val image = FileInputStream(png(width, height)).use { Image.decode(it, false, sideways) }
        assertNotNull(image)
        return image!!
    }
}
