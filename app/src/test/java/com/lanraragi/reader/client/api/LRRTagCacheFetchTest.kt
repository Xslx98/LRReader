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
 * fetch starts, over the client the caller passes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class LRRTagCacheFetchTest {

    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build()

    /** What the caller reports as the active server's base URL. */
    private var activeUrl: String? = null

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        activeUrl = null
        LRRTagCache.clear()
    }

    @After
    fun tearDown() {
        LRRTagCache.clear()
        server.shutdown()
    }

    @Test
    fun fetchesStatsFromTheActiveServer() = runBlocking {
        activeUrl = server.url("/").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))

        val tags = LRRTagCache.getTags(client, ::activeUrl)

        assertEquals(listOf(LRRTagStat("artist", "john", 3)), tags)
        val request = server.takeRequest(2, TimeUnit.SECONDS)!!
        assertEquals("/api/database/stats", request.requestUrl!!.encodedPath)
    }

    @Test
    fun noActiveServerYieldsEmptyAndBacksOff() = runBlocking {
        val tags = LRRTagCache.getTags(client, ::activeUrl)

        assertTrue(tags.isEmpty())
        assertEquals(0, server.requestCount)
        // The failed attempt counts: no refetch on every search-bar open.
        assertEquals(false, LRRTagCache.needsRefresh())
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
        val fetch = launch(Dispatchers.IO) { LRRTagCache.getTags(client, ::activeUrl) }
        server.takeRequest(2, TimeUnit.SECONDS)!!

        LRRTagCache.clear()
        fetch.join()

        assertTrue(LRRTagCache.suggest("jo").isEmpty())
    }

    @Test
    fun requireTags_reportsAFailedFirstFetch_thenServesTheCache() = runBlocking {
        activeUrl = server.url("/").toString()
        server.enqueue(MockResponse().setResponseCode(500))
        val failure = runCatching { LRRTagCache.requireTags(client, force = false, ::activeUrl) }
        assertTrue(failure.exceptionOrNull() is IOException)

        // No back-off: the user sees the error and asks again.
        server.enqueue(MockResponse().setBody("[]"))
        assertTrue(LRRTagCache.requireTags(client, force = false, ::activeUrl).isEmpty())
        // A server without tags is an answer, not an empty cache.
        assertTrue(LRRTagCache.requireTags(client, force = false, ::activeUrl).isEmpty())
        assertEquals(2, server.requestCount)
    }

    @Test
    fun requireTags_forced_asksAgain_andReportsTheFailure() = runBlocking {
        activeUrl = server.url("/").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        server.enqueue(MockResponse().setResponseCode(500))
        LRRTagCache.requireTags(client, force = false, ::activeUrl)

        val failure = runCatching { LRRTagCache.requireTags(client, force = true, ::activeUrl) }

        assertTrue(failure.exceptionOrNull() is IOException)
        // The failure costs the cache nothing.
        assertEquals("john", LRRTagCache.requireTags(client, force = false, ::activeUrl).single().text)
    }

    /** Adding or editing a server makes it active without clearing the cache. */
    @Test
    fun requireTags_neverServesAnotherServersTags() = runBlocking {
        activeUrl = server.url("/one").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        LRRTagCache.requireTags(client, force = false, ::activeUrl)

        activeUrl = server.url("/two").toString()
        server.enqueue(MockResponse().setResponseCode(500))
        val failure = runCatching { LRRTagCache.requireTags(client, force = false, ::activeUrl) }
        assertTrue(failure.exceptionOrNull() is IOException)

        server.enqueue(MockResponse().setBody("[]"))
        assertTrue(LRRTagCache.requireTags(client, force = false, ::activeUrl).isEmpty())
    }

    /** The search suggestions: another server's tags are wrong, none are better. */
    @Test
    fun getTags_dropsAnotherServersTags_evenWhenTheNewOneFails() = runBlocking {
        activeUrl = server.url("/one").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        LRRTagCache.getTags(client, ::activeUrl)

        activeUrl = server.url("/two").toString()
        server.enqueue(MockResponse().setResponseCode(500))
        assertTrue(LRRTagCache.getTags(client, ::activeUrl).isEmpty())
        assertTrue(LRRTagCache.suggest("john").isEmpty())

        activeUrl = server.url("/three").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"mary","weight":1}]"""))
        assertEquals("mary", LRRTagCache.getTags(client, ::activeUrl).single().text)
    }

    /** Old tags beat none when the server is away. */
    @Test
    fun requireTags_unforced_fallsBackToExpiredTags() = runBlocking {
        activeUrl = server.url("/").toString()
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        LRRTagCache.requireTags(client, force = false, ::activeUrl)
        LRRTagCache::class.java.getDeclaredField("lastFetchTime").apply { isAccessible = true }.set(LRRTagCache, 1L)
        server.enqueue(MockResponse().setResponseCode(500))

        assertEquals("john", LRRTagCache.requireTags(client, force = false, ::activeUrl).single().text)
        assertEquals(2, server.requestCount)
    }

    /** A fetch cancelled with its screen does not hold off the next one for the retry window. */
    @Test
    fun aCancelledFetchIsRetriedAtOnce() = runBlocking {
        activeUrl = server.url("/").toString()
        server.enqueue(MockResponse().setBody("[]").setHeadersDelay(1500, TimeUnit.MILLISECONDS))
        val first = launch(Dispatchers.IO) { LRRTagCache.getTags(client, ::activeUrl) }
        server.takeRequest(2, TimeUnit.SECONDS)!!
        first.cancelAndJoin()

        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        val tags = LRRTagCache.getTags(client, ::activeUrl)

        assertEquals(listOf(LRRTagStat("artist", "john", 3)), tags)
    }
}
