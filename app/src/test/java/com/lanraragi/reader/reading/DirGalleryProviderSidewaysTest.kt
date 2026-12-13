package com.lanraragi.reader.reading

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.GalleryProvider
import com.lanraragi.framework.lib.glgallery.PageRotation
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
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * A reader provider hands its sideways predicate to the decode
 * (plan-straighten-sideways-spreads-2026-12 §6): a spread stored sideways,
 * decoded once its book's upright spreads are known, is sampled for the
 * halves of the turned page, finer than the same page shown unturned.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class DirGalleryProviderSidewaysTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private class RecordingListener : GalleryProvider.Listener {
        val dataChanged = CountDownLatch(1)
        val widths = ConcurrentHashMap<Int, Int>()
        @Volatile
        var latch = CountDownLatch(0)
        override fun onDataChanged() = dataChanged.countDown()
        override fun onPageWait(index: Int) = Unit
        override fun onPagePercent(index: Int, percent: Float) = Unit
        override fun onPageSucceed(index: Int, image: ImageWrapper) {
            widths[index] = image.width
            latch.countDown()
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
        Image.screenWidth = 135
        Image.screenHeight = 300
        Image.splitWideSource = { true }
        // Two upright spreads, then the same spread stored sideways.
        png("001.png", 840, 600)
        png("002.png", 840, 600)
        png("003.png", 600, 840)
    }

    @After
    fun tearDown() {
        Image.pageFitSource = { PageFit.FIT }
        Image.splitWideSource = { false }
    }

    private fun png(name: String, width: Int, height: Int) {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            FileOutputStream(File(tmp.root, name)).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
    }

    /** The decoded width of page 2 after pages 0 and 1, with straightening [on]. */
    private fun sidewaysPageWidth(on: Boolean): Int {
        val provider = DirGalleryProvider(StorageFile(tmp.root), ctx, "sideways-arc-$on")
        val listener = RecordingListener()
        provider.setListener(listener)
        provider.setGLRoot(immediateGlRoot())
        provider.start()
        // After start, which seeds it from the setting.
        provider.setStraightenSideways(on)
        try {
            assertTrue("pages listed", listener.dataChanged.await(10, TimeUnit.SECONDS))
            listener.latch = CountDownLatch(2)
            provider.request(0)
            provider.request(1)
            assertTrue("the spreads shown", listener.latch.await(10, TimeUnit.SECONDS))

            listener.latch = CountDownLatch(1)
            provider.request(2)
            assertTrue("the sideways page shown", listener.latch.await(10, TimeUnit.SECONDS))
            assertTrue("recognised either way", provider.isSidewaysSpread(2))
            assertEquals(if (on) PageRotation.ROTATION_270 else PageRotation.ROTATION_0, provider.pageRotation(2))
            return listener.widths.getValue(2)
        } finally {
            provider.stop()
        }
    }

    @Test
    fun `a spread stored sideways is decoded for its turned halves`() {
        val unturned = sidewaysPageWidth(on = false)
        val turned = sidewaysPageWidth(on = true)
        assertTrue("turned $turned px wide, finer than unturned $unturned px", turned > unturned)
    }
}
