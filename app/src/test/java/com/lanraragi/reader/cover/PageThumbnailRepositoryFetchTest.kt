package com.lanraragi.reader.cover

import android.graphics.Bitmap
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * The page-thumbnail fetch loop against a MockWebServer LANraragi: a
 * thumbnail the server is still generating (202) and a server error are
 * asked for again after the backoff; a client error fails at once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageThumbnailRepositoryFetchTest {

    private val server = MockWebServer()
    private lateinit var baseUrl: String

    /** Answers in order; once they run out the thumbnail is ready. */
    private val answers = ConcurrentLinkedQueue<MockResponse>()

    /** When each request reached the server (System.nanoTime). */
    private val arrivals = CopyOnWriteArrayList<Long>()

    private val thumbnail: ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(8, 12, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                arrivals += System.nanoTime()
                return answers.poll() ?: MockResponse().setBody(Buffer().write(thumbnail))
            }
        }
        server.start()
        baseUrl = server.url("").toString().removeSuffix("/")
        ServiceRegistry.initializeForTest(
            coroutine = CoroutineModule(),
            network = stubNetworkModule(OkHttpClient()),
        )
        PageThumbnailCache.clearCache()
    }

    @After
    fun tearDown() {
        awaitUntil(timeoutMs = 3_000) { PageThumbnailRepository.inFlightCount() == 0 }
        PageThumbnailCache.clearCache()
        server.shutdown()
    }

    private fun load(arcid: String): Result<Bitmap> = runBlocking {
        withTimeout(15_000) { PageThumbnailRepository.loadThumbnail(arcid, 0, baseUrl) }
    }

    private fun gapMs(): Long = TimeUnit.NANOSECONDS.toMillis(arrivals[1] - arrivals[0])

    @Test(timeout = 30_000)
    fun `a thumbnail still being generated is asked for again after the backoff`() {
        val arcid = "a".repeat(40)
        answers += MockResponse().setResponseCode(202).setBody("""{"job":1}""")

        val result = load(arcid)

        val bitmap = result.getOrThrow()
        assertEquals(8, bitmap.width)
        assertEquals(2, arrivals.size)
        assertTrue("the second request came ${gapMs()} ms after the first, before the 1 s backoff", gapMs() >= 900)
        assertSame("the loaded thumbnail is cached", bitmap, PageThumbnailCache.get(arcid, 0))
    }

    @Test(timeout = 30_000)
    fun `a server error is retried after the backoff`() {
        answers += MockResponse().setResponseCode(500)

        val result = load("b".repeat(40))

        assertTrue("got ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(2, arrivals.size)
        assertTrue("the retry came ${gapMs()} ms after the failure, before the 1 s backoff", gapMs() >= 900)
    }

    @Test(timeout = 30_000)
    fun `a client error fails at once without another request`() {
        answers += MockResponse().setResponseCode(404)

        val result = load("d".repeat(40))

        assertEquals(404, (result.exceptionOrNull() as LRRHttpException).code)
        assertEquals(1, arrivals.size)
    }
}
