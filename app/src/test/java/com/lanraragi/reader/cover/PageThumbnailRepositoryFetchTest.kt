package com.lanraragi.reader.cover

import android.graphics.Bitmap
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.containedTestScope
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.module.ICoroutineModule
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.cancel
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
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
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicInteger

/**
 * The page-thumbnail fetch loop against a MockWebServer LANraragi: a
 * thumbnail the server is still generating (202) and a server error are
 * asked for again after the backoff; a client error fails at once.
 *
 * The loop runs in the module's IO scope, here on the test scheduler: the
 * backoff is virtual time (read off the scheduler), the requests are real.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageThumbnailRepositoryFetchTest {

    @get:Rule val appState = AppStateResetRule()

    private val server = MockWebServer()
    private lateinit var baseUrl: String

    /** Answers in order; once they run out the thumbnail is ready. */
    private val answers = ConcurrentLinkedQueue<MockResponse>()

    private val requests = AtomicInteger()

    private val thumbnail: ByteArray = ByteArrayOutputStream().also {
        Bitmap.createBitmap(8, 12, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it)
    }.toByteArray()

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests.incrementAndGet()
                return answers.poll() ?: MockResponse().setBody(Buffer().write(thumbnail))
            }
        }
        server.start()
        baseUrl = server.url("").toString().removeSuffix("/")
        PageThumbnailCache.clearCache()
    }

    /** Runs [block] with the repository's fetches on the test's virtual clock. */
    private fun onVirtualTime(block: suspend TestScope.() -> Unit) = runTest {
        val fetches = containedTestScope() + StandardTestDispatcher(testScheduler)
        ServiceRegistry.initializeForTest(
            coroutine = object : ICoroutineModule by CoroutineModule() {
                override val ioScope = fetches
            },
            network = stubNetworkModule(OkHttpClient()),
        )
        try {
            block()
        } finally {
            fetches.cancel()
        }
    }

    @After
    fun tearDown() {
        awaitUntil(timeoutMs = 3_000) { PageThumbnailRepository.inFlightCount() == 0 }
        PageThumbnailCache.clearCache()
        server.shutdown()
    }

    @Test
    fun profileAndSourceIsolateWarmHitsAndDiskSurvivesMemoryEviction() = onVirtualTime {
        val root = java.nio.file.Files.createTempDirectory("preview-test").toFile()
        val cache = PreviewDiskStore(root)
        val key = PreviewKey(1, baseUrl, "1".repeat(40), 0, "r")
        suspend fun read(k: PreviewKey) = PageThumbnailRepository.load(k, null, cache, 65536L).getOrThrow()
        val first = read(key)
        assertSame(first, read(key))
        PageThumbnailCache.clearCache()
        read(key)
        assertEquals(1, requests.get())
        val other = key.copy(profile = 2)
        read(other)
        PageThumbnailCache.invalidate(key)
        assertEquals(null, PageThumbnailCache.get(key.memoryKey, 0))
        org.junit.Assert.assertNotNull(PageThumbnailCache.get(other.memoryKey, 0))
        read(key.copy(revision = "r2"))
        assertEquals(3, requests.get())
        cache.clear()
        PageThumbnailCache.clearCache()
        read(key)
        assertEquals(4, requests.get())
    }

    @Test
    fun localWorkerAndLegacyNamesUseTheSameZeroBasedPageWithoutServer() = onVirtualTime {
        val root = java.nio.file.Files.createTempDirectory("offline-book").toFile()
        com.lanraragi.reader.download.DownloadPageNaming.pageFile(root, 0, "one.PNG").writeBytes(thumbnail)
        root.resolve("00000002.jpg").writeBytes(thumbnail)
        val book = PreviewBook(1, "", "book", 2, com.lanraragi.reader.storage.StorageFile(root))
        for (page in 0..1) {
            assertEquals(12, book.fetch(page).getOrThrow().height)
            assertEquals(8, book.cached(page)?.width)
        }
        val reopened = PreviewBook(1, "", "book", 2, com.lanraragi.reader.storage.StorageFile(root))
        assertSame(book.cached(0), reopened.cached(0))
        root.resolve("0001.PNG").writeBytes(byteArrayOf(0))
        assertEquals(null, reopened.fetch(0).getOrNull())
        assertEquals(0, requests.get())
    }

    @Test
    fun localRenditionWorksOfflineEvenAfterDiskCorruption() = onVirtualTime {
        val root = java.nio.file.Files.createTempDirectory("local-preview").toFile()
        val file = root.resolve("00000001.png").apply { writeBytes(thumbnail) }
        val cache = PreviewDiskStore(root.resolve("cache"))
        val key = PreviewKey(1, "", "offline", 0, "r")
        cache.write(key, byteArrayOf(1, 2, 3), cache.epoch, 65536L)
        val first = PageThumbnailRepository.load(key, file, cache, 65536L).getOrThrow()
        assertEquals(8, first.width)
        PageThumbnailCache.clearCache()
        assertEquals(12, PageThumbnailRepository.load(key, null, cache, 65536L).getOrThrow().height)
        assertEquals(0, requests.get())
    }

    private suspend fun load(arcid: String): Result<Bitmap> =
        PageThumbnailRepository.loadThumbnail(arcid, 0, baseUrl)

    @Test(timeout = 30_000)
    fun `a thumbnail still being generated is asked for again after the backoff`() = onVirtualTime {
        val arcid = "a".repeat(40)
        answers += MockResponse().setResponseCode(202).setBody("""{"job":1}""")

        val result = load(arcid)

        val bitmap = result.getOrThrow()
        assertEquals(8, bitmap.width)
        assertEquals(2, requests.get())
        assertEquals("one backoff of 1 s lies between the two requests", 1_000L, currentTime)
        assertSame("the loaded thumbnail is cached", bitmap, PageThumbnailCache.get(PreviewKey(0, baseUrl, arcid, 0, "").memoryKey, 0))
    }

    @Test(timeout = 30_000)
    fun htmlAndTruncatedJpegDoNotPoisonTheCacheOrRetry() = onVirtualTime {
        answers += MockResponse().setHeader("Content-Type", "text/html").setBody(Buffer().write(thumbnail))
        answers += MockResponse().setChunkedBody(Buffer().write(byteArrayOf(-1, -40, -1, -32, 0, 16)), 2)
        val id = "e".repeat(40)
        assertTrue(load(id).isFailure)
        assertTrue(load(id).isFailure)
        assertEquals(null, PageThumbnailCache.get(PreviewKey(0, baseUrl, id, 0, "").memoryKey, 0))
        assertEquals(2, requests.get())
        assertEquals(0L, currentTime)
    }

    @Test(timeout = 30_000)
    fun oversizedDeclaredInputIsNotRetried() = onVirtualTime {
        answers += MockResponse().setHeader("Content-Length", Long.MAX_VALUE)
        val result = load("f".repeat(40))
        assertTrue(result.exceptionOrNull() is com.lanraragi.reader.client.api.LRRBodyTooLargeException)
        assertEquals(1, requests.get())
    }

    @Test(timeout = 30_000)
    fun chunkedLongStripIsSampledBeforeItEntersTheCache() = onVirtualTime {
        val png = ByteArrayOutputStream()
        Bitmap.createBitmap(48, 12_000, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, png)
        answers += MockResponse().setChunkedBody(Buffer().write(png.toByteArray()), 100)
        val bitmap = load("c".repeat(40)).getOrThrow()
        assertEquals(3000, bitmap.height)
        assertEquals(12, bitmap.width)
    }

    @Test(timeout = 30_000)
    fun `a server error is retried after the backoff`() = onVirtualTime {
        answers += MockResponse().setResponseCode(500)

        val result = load("b".repeat(40))

        assertTrue("got ${result.exceptionOrNull()}", result.isSuccess)
        assertEquals(2, requests.get())
        assertEquals("one backoff of 1 s lies between the failure and the retry", 1_000L, currentTime)
    }

    @Test(timeout = 30_000)
    fun `a client error fails at once without another request`() = onVirtualTime {
        answers += MockResponse().setResponseCode(404)

        val result = load("d".repeat(40))

        assertEquals(404, (result.exceptionOrNull() as LRRHttpException).code)
        assertEquals(1, requests.get())
        assertEquals("no backoff was waited", 0L, currentTime)
    }
}
