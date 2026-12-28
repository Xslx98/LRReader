package com.lanraragi.reader.client.api

import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class PageHeaderApiTest {
    private val mock = MockWebServer()
    private val id = "1".repeat(40)
    private val path = "/api/archives/$id/page?path=10%20a.jpg"
    private val base get() = mock.url("/books").toString()
    private val client = LRRPageHeaderApi.Transport(OkHttpClient.Builder().addNetworkInterceptor {
        it.proceed(it.request().newBuilder().header("Authorization", "fixture").build())
    }.build())

    @Before
    fun start() = mock.start()

    @After
    fun stop() = mock.shutdown()

    @Test
    fun partialAndIgnoredRangesNeverConsumeMoreThanTheCap() = runBlocking {
        mock.enqueue(MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-2/30").setBody("abc"))
        mock.enqueue(MockResponse().setBody("b".repeat(65536)))
        val partial = LRRPageHeaderApi.read(client, base, id, path) { it.readBytes().decodeToString() }
        assertEquals("abc", partial.value)
        val request = mock.takeRequest()
        assertEquals("/books$path", request.path)
        assertEquals("bytes=0-32767", request.getHeader("Range"))
        assertEquals("identity", request.getHeader("Accept-Encoding"))
        assertEquals("fixture", request.getHeader("Authorization"))
        val full = LRRPageHeaderApi.read(client, base, id, path) { it.readBytes().size }
        assertEquals(32768, full.value)
        assertEquals(200, full.code)
    }

    @Test
    fun onlyTheListedPageOfThisMountedArchiveCanBeProbed() {
        val paths = listOf(
            mock.url("/other$path").toString(), "https://example.invalid$path",
            "../other$path", path.replace(id, "2".repeat(40)), path.replace("/page?", "/files?"),
            path.substringBefore('?'), "$path&path=x", "$path#x", path.replace("10%20a.jpg", "..%2Fname"),
        )
        for (url in paths) {
            assertThrows(IOException::class.java) { runBlocking { LRRPageHeaderApi.read(client, base, id, url) { it.read() } } }
        }
        assertEquals(0, mock.requestCount)
    }

    @Test
    fun malformedRangesAndRedirectsDoNotInvokeTheParserOrRetry() = runBlocking {
        val responses = listOf(
            MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 5-7/8"),
            MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-3/8"),
            MockResponse().setResponseCode(206).setHeader("Content-Range", "bytes 0-2/2"),
            MockResponse().setHeader("Content-Encoding", "gzip"),
            MockResponse().addHeader("Content-Encoding", "gzip").addHeader("Content-Encoding", "identity"),
            MockResponse().addHeader("Content-Type", "multipart/byteranges").addHeader("Content-Type", "image/png"),
            MockResponse().setHeader("Content-Type", "multipart/byteranges"),
            MockResponse().setResponseCode(302).setHeader("Location", mock.url("/outside")),
            MockResponse().setResponseCode(503).setHeader("Retry-After", "0"),
            MockResponse().setResponseCode(202), MockResponse().setResponseCode(401), MockResponse().setResponseCode(429),
        )
        for (response in responses) mock.enqueue(response.setBody("bad"))
        repeat(responses.size) {
            val result = LRRPageHeaderApi.read(client, base, id, path) { fail("Unexpected body") }
            assertNull(result.value)
        }
        assertEquals(responses.size, mock.requestCount)
    }

    @Test
    fun cancellationClosesBlockedRead() = runBlocking {
        // Longer than the cancellation bound, shorter than MockWebServer's own shutdown timeout.
        mock.enqueue(MockResponse().setBody("abc").setBodyDelay(2500, TimeUnit.MILLISECONDS))
        val entered = kotlinx.coroutines.CompletableDeferred<Unit>()
        val job = launch(Dispatchers.IO) {
            LRRPageHeaderApi.read(client, base, id, path) {
                entered.complete(Unit)
                it.read()
            }
        }
        assertNotNull(mock.takeRequest(2, TimeUnit.SECONDS))
        withTimeout(1500) { entered.await() }
        job.cancel()
        withTimeout(1000) { job.join() }
        assertTrue(job.isCancelled)
    }
}
