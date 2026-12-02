package com.lanraragi.reader.reading

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.GalleryProvider
import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.view.GLRoot
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.framework.lib.image.PageFit
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.storage.StorageFile
import org.junit.After
import org.junit.Assert.assertEquals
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
import java.io.FileOutputStream
import java.lang.reflect.Proxy
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * A page whose decode started before a page-scaling change is refused when it
 * publishes; the bind that asked for it meanwhile was dropped as a duplicate
 * while the page was pending, so the provider must decode it again itself.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DirGalleryProviderPageFitTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private class RecordingListener : GalleryProvider.Listener {
        val dataChanged = CountDownLatch(1)
        val pageShown = CountDownLatch(1)
        val shown = mutableListOf<Pair<Int, Int>>()
        override fun onDataChanged() = dataChanged.countDown()
        override fun onPageWait(index: Int) = Unit
        override fun onPagePercent(index: Int, percent: Float) = Unit
        override fun onPageSucceed(index: Int, image: ImageWrapper) {
            synchronized(shown) { shown += index to image.width }
            pageShown.countDown()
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

    @Before
    fun setUp() {
        ServiceRegistry.initializeForTest(CoroutineModule())
        // A 135x300 screen: FIT samples a 1200x1200 page by 8 (150 wide),
        // FIT_WIDTH by 4 (300 wide).
        Image.screenWidth = 135
        Image.screenHeight = 300
        for (name in listOf("001.png", "002.png")) {
            val bitmap = Bitmap.createBitmap(1200, 1200, Bitmap.Config.ARGB_8888)
            try {
                FileOutputStream(File(tmp.root, name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
            } finally {
                bitmap.recycle()
            }
        }
    }

    @After
    fun tearDown() {
        Image.pageFitSource = { PageFit.FIT }
    }

    @Test
    fun `page decoded for the old fit is decoded again for the new one`() {
        // The first reader decode reads FIT; the user switches to fit-width
        // before it publishes.
        val reads = AtomicInteger()
        Image.pageFitSource = { if (reads.getAndIncrement() == 0) PageFit.FIT else PageFit.FIT_WIDTH }
        val provider = DirGalleryProvider(StorageFile(tmp.root), ctx, "pagefit-arc")
        val listener = RecordingListener()
        provider.setListener(listener)
        provider.setGLRoot(immediateGlRoot())
        provider.start()
        try {
            assertTrue("pages listed", listener.dataChanged.await(10, TimeUnit.SECONDS))

            provider.request(0)

            assertTrue("page 0 shown", listener.pageShown.await(10, TimeUnit.SECONDS))
            val first = synchronized(listener.shown) { listener.shown.first() }
            assertEquals("the first page shown is page 0", 0, first.first)
            assertEquals("sampled for fit-width, not the old fit", 300, first.second)
            assertTrue("the fit-width decode is cached", provider.hasCache(0))
        } finally {
            provider.stop()
        }
    }
}
