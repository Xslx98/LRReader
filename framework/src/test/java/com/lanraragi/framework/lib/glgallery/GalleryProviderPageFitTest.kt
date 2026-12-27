package com.lanraragi.framework.lib.glgallery

import android.graphics.Bitmap
import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.framework.lib.image.PageFit
import com.lanraragi.framework.lib.image.ReaderSampling
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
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

/**
 * A reader page decoded for one page fit must not outlive a change to
 * another: a decode still running when the user changes page scaling would
 * otherwise publish its old sampling into the cache, and the page stays
 * blurry (or needlessly large) until it scrolls away.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryProviderPageFitTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class RecordingListener : GalleryProvider.Listener {
        val succeeded = mutableListOf<Int>()
        override fun onDataChanged() = Unit
        override fun onPageWait(index: Int) = Unit
        override fun onPagePercent(index: Int, percent: Float) = Unit
        override fun onPageSucceed(index: Int, image: ImageWrapper) {
            succeeded += index
        }
        override fun onPageFailed(index: Int, error: String?) = Unit
        override fun onDataChanged(index: Int) = Unit
    }

    private val provider = StubGalleryProvider(10)
    private val listener = RecordingListener()
    private var readerFit = PageFit.FIT
    private var splitWide = false

    @Before
    fun setUp() {
        Image.screenWidth = 270
        Image.screenHeight = 600
        Image.pageFitSource = { readerFit }
        Image.splitWideSource = { splitWide }
        provider.setListener(listener)
        provider.setGLRoot(immediateGlRoot())
    }

    @After
    fun tearDown() {
        Image.screenWidth = 0
        Image.screenHeight = 0
        Image.pageFitSource = { PageFit.FIT }
        Image.splitWideSource = { false }
    }

    /** A reader decode of a 270x2700 strip under the current [readerFit]. */
    private fun readerPage(sampling: ReaderSampling? = null): Image {
        val file = File(tmp.root, "strip.png")
        if (!file.exists()) {
            val bitmap = Bitmap.createBitmap(270, 2700, Bitmap.Config.ARGB_8888)
            try {
                FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                bitmap.recycle()
            }
        }
        val image = FileInputStream(file).use { Image.decode(it, false, sampling = sampling) }
        assertNotNull(image)
        return image!!
    }

    @Test
    fun twoProvidersUseIndependentSamplingAndRejectStaleWarmPages() {
        val other = StubGalleryProvider(10)
        val local = ReaderSampling(PageFit.FIT_WIDTH, true)
        provider.configureSampling(local)
        val warm = readerPage()
        assertFalse(provider.notifyPageSucceed(1, warm))
        assertTrue(other.notifyPageSucceed(1, warm))
        val fresh = readerPage(provider.sampling)
        assertEquals(PageFit.FIT_WIDTH, fresh.readerFit)
        assertTrue(fresh.readerSplitWide)
        assertTrue(provider.notifyPageSucceed(1, fresh))
        provider.configureSampling(local)
        assertTrue(provider.hasCache(1))
        provider.configureSampling(local.copy(splitWide = false))
        assertFalse(provider.hasCache(1))
        assertTrue(other.hasCache(1))
        assertEquals(PageFit.FIT, Image.pageFitSource())
        assertFalse(Image.splitWideSource())
    }

    @Test
    fun `reader decode records the fit it was sampled for`() {
        readerFit = PageFit.FIT_WIDTH
        val page = readerPage()
        assertEquals(PageFit.FIT_WIDTH, page.readerFit)
        page.recycle()
    }

    @Test
    fun `page for the current fit is published and cached`() {
        val page = readerPage()

        assertTrue(provider.notifyPageSucceed(2, page))

        assertEquals(listOf(2), listener.succeeded)
        assertTrue(provider.hasCache(2))
    }

    @Test
    fun `page decoded before a fit change is refused and left to the caller`() {
        val stale = readerPage()
        readerFit = PageFit.FIT_WIDTH

        assertFalse(provider.notifyPageSucceed(2, stale))

        assertTrue("nothing shown", listener.succeeded.isEmpty())
        assertFalse("nothing cached", provider.hasCache(2))
        assertFalse("the caller owns the refused page", stale.isRecycled)
        stale.recycle()
        provider.request(2)
        assertEquals("the page is decoded again", listOf(2), provider.requested)
    }

    @Test
    fun `fit change drops the pages decoded for the old fit`() {
        provider.notifyPageSucceed(1, readerPage())
        provider.notifyPageSucceed(2, readerPage())
        readerFit = PageFit.FIT_WIDTH

        provider.onPageFitChanged()

        assertFalse(provider.hasCache(1))
        assertFalse(provider.hasCache(2))
        provider.request(1)
        assertEquals(listOf(1), provider.requested)
    }

    @Test
    fun `image outside the reader is never refused`() {
        val drawn = pageImage(10, 10)
        assertNull(drawn.readerFit)
        readerFit = PageFit.FIT_WIDTH

        assertTrue(provider.notifyPageSucceed(4, drawn))
        assertTrue(provider.hasCache(4))
    }

    @Test
    fun `reader decode records whether wide pages were split`() {
        splitWide = true
        val page = readerPage()
        assertTrue(page.readerSplitWide)
        page.recycle()
    }

    @Test
    fun `page decoded before split was switched is refused`() {
        val stale = readerPage()
        splitWide = true

        assertFalse(provider.notifyPageSucceed(2, stale))

        assertTrue("nothing shown", listener.succeeded.isEmpty())
        assertFalse("nothing cached", provider.hasCache(2))
        stale.recycle()
    }

    @Test
    fun `page decoded under the current split setting is published`() {
        splitWide = true
        val page = readerPage()

        assertTrue(provider.notifyPageSucceed(2, page))
        assertTrue(provider.hasCache(2))
    }
}
