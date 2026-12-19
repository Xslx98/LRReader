package com.lanraragi.framework.lib.glgallery

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.view.GLRoot
import com.lanraragi.framework.lib.image.Image
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Audit 2026-10-06 N3: a decoded page bigger than the whole reader cache
 * budget used to be put into the LruCache, evicted at once, released to zero
 * references and recycled before the GL thread could obtain it; the adapter
 * then re-requested the page forever.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class GalleryProviderOversizedPageTest {

    private class RecordingListener : GalleryProvider.Listener {
        val succeeded = mutableListOf<Pair<Int, ImageWrapper>>()
        override fun onDataChanged() = Unit
        override fun onPageWait(index: Int) = Unit
        override fun onPagePercent(index: Int, percent: Float) = Unit
        override fun onPageSucceed(index: Int, image: ImageWrapper) {
            succeeded += index to image
        }
        override fun onPageFailed(index: Int, error: String?) = Unit
        override fun onDataChanged(index: Int) = Unit
    }

    @Before
    fun setUp() {
        Image.screenWidth = 1080
        Image.screenHeight = 1920
    }

    @After
    fun forgetTheScreen() {
        Image.screenWidth = 0
        Image.screenHeight = 0
    }

    @Test
    fun `page bigger than the cache budget is delivered alive and not cached`() {
        val pageBytes = 100 * 100 * 4
        val provider = StubGalleryProvider(10, cacheMaxBytes = pageBytes - 1)
        val listener = RecordingListener()
        provider.setListener(listener)
        provider.setGLRoot(immediateGlRoot())

        provider.notifyPageSucceed(3, pageImage(100, 100))

        assertEquals(1, listener.succeeded.size)
        val (index, wrapper) = listener.succeeded.single()
        assertEquals(3, index)
        // The GL thread can take its reference: the image was not recycled.
        assertTrue("oversized page must survive until shown", wrapper.obtain())
        assertTrue(wrapper.isUncached)
        assertFalse(provider.hasCache(3))
        // Showing then dropping the page recycles it (no other owner).
        wrapper.release()
        assertTrue(wrapper.isImageRecycled)
    }

    @Test
    fun `page within the budget stays cached`() {
        val provider = StubGalleryProvider(10, cacheMaxBytes = 100 * 100 * 4)
        val listener = RecordingListener()
        provider.setListener(listener)
        provider.setGLRoot(immediateGlRoot())

        provider.notifyPageSucceed(1, pageImage(100, 100))

        val wrapper = listener.succeeded.single().second
        assertFalse(wrapper.isUncached)
        assertTrue(provider.hasCache(1))
        provider.request(1)
        assertTrue("a cached page is served without a new decode", provider.requested.isEmpty())
    }

    /**
     * Audit PERF-07: the budget counts the resident bytes, not width x height x 4.
     * An RGB_565 page keeps its 2-byte source plus a 4-byte ARGB_8888 upload copy.
     */
    @Test
    fun `non-8888 page is charged its source plus the upload copy`() {
        val bitmap = Bitmap.createBitmap(100, 100, Bitmap.Config.RGB_565)
        val page = Image.decode(BitmapDrawable(Resources.getSystem(), bitmap), hardware = false)!!
        assertEquals(bitmap.allocationByteCount + 100 * 100 * 4, page.byteCount)

        // A budget that holds an ARGB_8888 page of the same size refuses it.
        val provider = StubGalleryProvider(10, cacheMaxBytes = 100 * 100 * 4)
        val listener = RecordingListener()
        provider.setListener(listener)
        provider.setGLRoot(immediateGlRoot())
        provider.notifyPageSucceed(2, page)
        assertTrue(listener.succeeded.single().second.isUncached)
        assertFalse(provider.hasCache(2))
    }

    @Test
    fun `argb8888 page is charged four bytes per pixel`() {
        assertEquals(100 * 100 * 4, pageImage(100, 100).byteCount)
    }

    @Test
    fun `oversized page dropped during teardown is released`() {
        val provider = StubGalleryProvider(10, cacheMaxBytes = 16)
        // No listener / GLRoot: the provider is being torn down.
        val page = pageImage(100, 100)
        provider.notifyPageSucceed(0, page)
        assertFalse(provider.hasCache(0))
        assertTrue("nobody owns the dropped page, so it must be recycled", page.isRecycled)
    }
}
