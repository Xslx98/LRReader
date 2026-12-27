package com.lanraragi.reader.reading

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LrrFileListCache
import com.lanraragi.reader.resetReaderStatics
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderDetailPreloadTest {
    @Test
    fun radiusOneClipsOutOfRangeProgressWithoutMovingTheCenter() {
        assertEquals(listOf(0, 1), ReaderPageCache.detailPages(0, 3))
        assertEquals(listOf(2, 1), ReaderPageCache.detailPages(2, 3))
        assertEquals(listOf(2), ReaderPageCache.detailPages(3, 3))
        assertEquals(listOf(0), ReaderPageCache.detailPages(-1, 3))
        assertTrue(ReaderPageCache.detailPages(0, 0).isEmpty())
        assertTrue(ReaderPageCache.detailPages(Int.MAX_VALUE, 3).isEmpty())
        assertTrue(ReaderPageCache.detailPages(Int.MIN_VALUE, 3).isEmpty())
    }

    @Test(timeout = 30_000)
    fun slowPreviousPageCannotDelayTheResumeSlot() = exerciseWarmup(cancel = false)

    @Test(timeout = 30_000)
    fun cancellingAtThePreviousPageNeverStartsTheNextOne() = exerciseWarmup(cancel = true)

    @Test(timeout = 30_000)
    fun unavailableCenterStillAllowsBothNeighbors() = exerciseWarmup(cancel = false, centerMissing = true)

    private fun exerciseWarmup(cancel: Boolean, centerMissing: Boolean = false) = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val arcid = "b".repeat(40)
        ServiceRegistry.initializeForTest(network = stubNetworkModule(OkHttpClient()))
        Image.screenWidth = 1080
        Image.screenHeight = 1920
        val random = kotlin.random.Random(42)
        val bitmap = Bitmap.createBitmap(IntArray(128 * 128) { random.nextInt() }, 128, 128, Bitmap.Config.ARGB_8888)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        val slow = CountDownLatch(1)
        val release = CountDownLatch(1)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (centerMissing && request.path == "/1") return MockResponse().setResponseCode(404)
                    if (request.path == "/0") {
                        slow.countDown()
                        release.await(10, TimeUnit.SECONDS)
                    }
                    return MockResponse().setBody(Buffer().write(out.toByteArray()))
                }
            }
            val url = server.url("/").toString().trimEnd('/')
            LrrFileListCache.put(url, arcid, arrayOf("/0", "/1", "/2"))
            val job = ReaderPageCache.preloadForDetail(context, arcid, url, 1)
            try {
                assertTrue(slow.await(10, TimeUnit.SECONDS))
                assertEquals(!centerMissing, ReaderPageCache.hasWarmSlot(arcid, 1))
                if (cancel) job.cancel()
                release.countDown()
                withTimeout(10_000) { job.join() }
                assertEquals(cancel, job.isCancelled)
                val expected = if (cancel) listOf("/1", "/0") else listOf("/1", "/0", "/2")
                assertEquals(expected.size, server.requestCount)
                assertEquals(expected, List(expected.size) { server.takeRequest().path })
            } finally {
                release.countDown()
                job.cancel()
                job.join()
                ReaderPageCache.clearCache()
                resetReaderStatics()
            }
        }
    }

    @Test(timeout = 30_000)
    fun lateFileListDoesNotRecreatePurgedPages() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val arcid = "c".repeat(40)
        ServiceRegistry.initializeForTest(network = stubNetworkModule(OkHttpClient()))
        val listed = CountDownLatch(1)
        val release = CountDownLatch(1)
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    if (!request.path.orEmpty().endsWith("/files")) return MockResponse().setResponseCode(404)
                    listed.countDown()
                    release.await(10, TimeUnit.SECONDS)
                    return MockResponse().setBody("""{"job":-1,"pages":["/0"]}""")
                }
            }
            val url = server.url("/").toString().trimEnd('/')
            val job = ReaderPageCache.preloadForDetail(context, arcid, url, 0)
            try {
                assertTrue(listed.await(10, TimeUnit.SECONDS))
                assertTrue(ReaderPageCache.getCacheDir(context, arcid).exists())
                ReaderPageCache.clearDiskCache(context)
                release.countDown()
                withTimeout(10_000) { job.join() }
                assertEquals(1, server.requestCount)
                assertTrue(!ReaderPageCache.getCacheDir(context, arcid).exists())
            } finally {
                release.countDown()
                job.cancel()
                job.join()
                resetReaderStatics()
            }
        }
    }
}
