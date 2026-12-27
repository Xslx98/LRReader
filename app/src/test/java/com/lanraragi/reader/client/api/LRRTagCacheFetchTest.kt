package com.lanraragi.reader.client.api

import com.lanraragi.reader.client.api.data.LRRTagStat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * [LRRTagCache.getTags] fetches from the base URL the caller reports when the
 * fetch starts, over the client the cache was given.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class LRRTagCacheFetchTest {

    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build()
    private val cache = LRRTagCache { client }

    /** What the caller reports as the active server's base URL. */
    private var activeUrl: String? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        activeUrl = null
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun switchingWhileLoadingWithoutClearDiscardsOldIndex() = runBlocking {
        val url = java.util.concurrent.atomic.AtomicReference(server.url("/one").toString())
        val second = server.url("/two").toString()
        server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
            override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                if (url.getAndSet(second) != second) {
                    return MockResponse().setBody("""[{"namespace":"artist","text":"old","weight":1}]""")
                }
                return MockResponse().setBody("""[{"namespace":null,"text":"new","weight":1}]""")
            }
        }
        assertTrue(cache.requireTags(true, url::get).isEmpty())
        url.set(server.url("/one").toString())
        cache.getTags(url::get)
        assertTrue(cache.suggest("old").isEmpty())
        cache.getTags(url::get)
        assertEquals("new", cache.suggest(":new").single().text)
    }

    @Test
    fun fetchesStatsFromTheActiveServer() = runBlocking {
        activeUrl = server.url("/").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))

        val tags = cache.getTags(::activeUrl)

        assertEquals(listOf(LRRTagStat("artist", "john", 3)), tags)
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/api/database/stats", request.requestUrl!!.encodedPath)
    }

    @Test
    fun noActiveServerYieldsEmptyAndBacksOff() = runBlocking {
        val tags = cache.getTags(::activeUrl)

        assertTrue(tags.isEmpty())
        assertEquals(0, server.requestCount)
        // The failed attempt counts: no refetch on every search-bar open.
        assertEquals(false, cache.needsRefresh())
    }

    /** A profile switch while the stats are in flight keeps the old server's tags out. */
    @Test
    fun aSwitchDuringTheFetchDropsItsResult() = runBlocking {
        activeUrl = server.url("/").toString()
        server.enqueue(
            MockResponse()
                .setBody("""[{"namespace":"artist","text":"john","weight":3}]""")
                .setHeadersDelay(500, TimeUnit.MILLISECONDS)
        )
        val fetch = launch(Dispatchers.IO) { cache.getTags(::activeUrl) }
        server.takeRequest(2, TimeUnit.SECONDS)!!

        cache.clear()
        fetch.join()

        assertTrue(cache.suggest("jo").isEmpty())
    }

    @Test
    fun requireTags_reportsAFailedFirstFetch_thenServesTheCache() = runBlocking {
        activeUrl = server.url("/").toString()
        server.enqueue(MockResponse().setResponseCode(500))
        val failure = runCatching { cache.requireTags(force = false, ::activeUrl) }
        assertTrue(failure.exceptionOrNull() is IOException)

        // No back-off: the user sees the error and asks again.
        server.enqueue(MockResponse().setBody("[]"))
        assertTrue(cache.requireTags(force = false, ::activeUrl).isEmpty())
        // A server without tags is an answer, not an empty cache.
        assertTrue(cache.requireTags(force = false, ::activeUrl).isEmpty())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun requireTags_forced_asksAgain_andReportsTheFailure() = runBlocking {
        activeUrl = server.url("/").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        server.enqueue(MockResponse().setResponseCode(500))
        cache.requireTags(force = false, ::activeUrl)

        val failure = runCatching { cache.requireTags(force = true, ::activeUrl) }

        assertTrue(failure.exceptionOrNull() is IOException)
        // The failure costs the cache nothing.
        assertEquals("john", cache.requireTags(force = false, ::activeUrl).single().text)
    }

    /** Adding or editing a server makes it active without clearing the cache. */
    @Test
    fun requireTags_neverServesAnotherServersTags() = runBlocking {
        activeUrl = server.url("/one").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        cache.requireTags(force = false, ::activeUrl)

        activeUrl = server.url("/two").toString()
        server.enqueue(MockResponse().setResponseCode(500))
        val failure = runCatching { cache.requireTags(force = false, ::activeUrl) }
        assertTrue(failure.exceptionOrNull() is IOException)

        server.enqueue(MockResponse().setBody("[]"))
        assertTrue(cache.requireTags(force = false, ::activeUrl).isEmpty())
    }

    /** The search suggestions: another server's tags are wrong, none are better. */
    @Test
    fun getTags_dropsAnotherServersTags_evenWhenTheNewOneFails() = runBlocking {
        activeUrl = server.url("/one").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        cache.getTags(::activeUrl)

        activeUrl = server.url("/two").toString()
        server.enqueue(MockResponse().setResponseCode(500))
        assertTrue(cache.getTags(::activeUrl).isEmpty())
        assertTrue(cache.suggest("john").isEmpty())

        activeUrl = server.url("/three").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"mary","weight":1}]"""))
        assertEquals("mary", cache.getTags(::activeUrl).single().text)
    }

    /** Old tags beat none when the server is away. */
    @Test
    fun requireTags_unforced_fallsBackToExpiredTags() = runBlocking {
        activeUrl = server.url("/").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        cache.requireTags(force = false, ::activeUrl)
        LRRTagCache::class.java.getDeclaredField("lastFetchTime").apply { isAccessible = true }.set(cache, 1L)
        server.enqueue(MockResponse().setResponseCode(500))

        assertEquals("john", cache.requireTags(force = false, ::activeUrl).single().text)
        assertEquals(2, server.requestCount)
    }

    /** A fetch cancelled with its screen does not hold off the next one for the retry window. */
    @Test
    fun aCancelledFetchIsRetriedAtOnce() = runBlocking {
        activeUrl = server.url("/").toString()
        server.enqueue(MockResponse().setBody("[]").setHeadersDelay(1500, TimeUnit.MILLISECONDS))
        val first = launch(Dispatchers.IO) { cache.getTags(::activeUrl) }
        server.takeRequest(2, TimeUnit.SECONDS)!!
        first.cancelAndJoin()

        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        val tags = cache.getTags(::activeUrl)

        assertEquals(listOf(LRRTagStat("artist", "john", 3)), tags)
    }
}
