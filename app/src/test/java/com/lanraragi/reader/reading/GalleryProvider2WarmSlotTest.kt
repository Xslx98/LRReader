package com.lanraragi.reader.reading

import android.graphics.Bitmap
import com.lanraragi.framework.lib.glgallery.GalleryProvider
import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.util.GalleryUtils
import com.lanraragi.framework.lib.glview.view.GLRoot
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.framework.lib.image.PageFit
import com.lanraragi.reader.storage.StorageFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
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
 * The reader providers take the page the detail screen decoded ahead
 * (ReaderPageCache's warm slot) through [GalleryProvider2.consumeWarmSlot].
 * A page sampled for a page fit that has changed since (#198) is refused and
 * released, never cached; the page's first bind decodes it again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GalleryProvider2WarmSlotTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private class Provider : GalleryProvider2() {
        override fun onRequest(index: Int) = Unit
        override fun onForceRequest(index: Int) = Unit
        override fun onCancelRequest(index: Int) = Unit
        override fun getImageFilename(index: Int): String = "page_$index"
        override fun save(index: Int, file: StorageFile): Boolean = false
        override fun save(index: Int, dir: StorageFile, filename: String): StorageFile? = null

        suspend fun consume(arcid: String, page: Int): Boolean = consumeWarmSlot(arcid, page, "", "WarmSlotTest")
    }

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

    /** GLRoot whose idle listeners run immediately on the calling thread. */
    private fun immediateGlRoot(): GLRoot =
        Proxy.newProxyInstance(GLRoot::class.java.classLoader, arrayOf(GLRoot::class.java)) { _, method, args ->
            if (method.name == "addOnGLIdleListener") {
                (args!![0] as GLRoot.OnGLIdleListener).onGLIdle(null, false)
            }
            null
        } as GLRoot

    private val arcid = "warmslottest"
    private val provider = Provider()
    private val listener = RecordingListener()
    private var readerFit = PageFit.FIT

    @Before
    fun setUp() {
        GalleryUtils.setRenderThread()
        Image.screenWidth = 270
        Image.screenHeight = 600
        Image.pageFitSource = { readerFit }
        provider.setListener(listener)
        provider.setGLRoot(immediateGlRoot())
        provider.start()
    }

    @After
    fun tearDown() {
        provider.stop()
        Image.pageFitSource = { PageFit.FIT }
        // Empty the process-wide slot for the next test.
        ReaderPageCache.clearCache()
    }

    /** A reader decode of a 270x2700 strip under the current [readerFit]. */
    private fun readerPage(): Image {
        val file = File(tmp.root, "strip.png")
        if (!file.exists()) {
            val bitmap = Bitmap.createBitmap(270, 2700, Bitmap.Config.ARGB_8888)
            try {
                FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                bitmap.recycle()
            }
        }
        val image = FileInputStream(file).use { Image.decode(it, false) }
        assertNotNull(image)
        return image!!
    }

    @Test
    fun `a page for the current fit is published, cached and taken out of the slot`() = runBlocking<Unit> {
        ReaderPageCache.storeDecodedSlotForTest(arcid, 2, readerPage())

        assertTrue(provider.consume(arcid, 2))

        assertEquals(listOf(2), listener.succeeded)
        assertTrue(provider.hasCache(2))
        assertFalse("the slot is empty", ReaderPageCache.hasWarmSlot(arcid, 2))
    }

    @Test
    fun `a page decoded before a fit change is refused, released and not cached`() = runBlocking<Unit> {
        val stale = readerPage()
        ReaderPageCache.storeDecodedSlotForTest(arcid, 2, stale)
        readerFit = PageFit.FIT_WIDTH

        assertFalse(provider.consume(arcid, 2))

        assertTrue("nothing shown", listener.succeeded.isEmpty())
        assertFalse("nothing cached", provider.hasCache(2))
        assertTrue("the refused page is released", stale.isRecycled)
        assertFalse("the slot is consumed", ReaderPageCache.hasWarmSlot(arcid, 2))
    }

    @Test
    fun `another page's slot is left for its own consume`() = runBlocking<Unit> {
        val page = readerPage()
        ReaderPageCache.storeDecodedSlotForTest(arcid, 5, page)

        assertFalse(provider.consume(arcid, 2))

        assertTrue(listener.succeeded.isEmpty())
        assertTrue("the slot stays", ReaderPageCache.hasWarmSlot(arcid, 5))
        assertFalse(page.isRecycled)
    }

    @Test
    fun `a warm still decoding within the bound is waited for`() = runBlocking<Unit> {
        // Decoded up front: only the store lands inside the timed wait.
        val page = readerPage()
        val warm = launch(Dispatchers.Default) {
            delay(50)
            ReaderPageCache.storeDecodedSlotForTest(arcid, 2, page)
        }
        ReaderPageCache.registerActiveWarmupForTest(arcid, warm)

        assertTrue(provider.consume(arcid, 2))
        assertEquals(listOf(2), listener.succeeded)
    }

    @Test
    fun `a warm slower than the bound is not waited for`() = runBlocking<Unit> {
        val release = CompletableDeferred<Unit>()
        val warm: Job = launch(Dispatchers.Default) { release.await() }
        ReaderPageCache.registerActiveWarmupForTest(arcid, warm)

        val started = System.nanoTime()
        assertFalse(provider.consume(arcid, 2))
        val waitedMs = (System.nanoTime() - started) / 1_000_000

        assertTrue("waited ${waitedMs}ms", waitedMs in 250..2_000)
        assertTrue(listener.succeeded.isEmpty())
        release.complete(Unit)
    }

    @Test
    fun `a page arriving after stop is released`() = runBlocking<Unit> {
        val page = readerPage()
        ReaderPageCache.storeDecodedSlotForTest(arcid, 2, page)
        provider.stop()

        provider.consume(arcid, 2)

        assertTrue(listener.succeeded.isEmpty())
        assertTrue(page.isRecycled)
    }
}
