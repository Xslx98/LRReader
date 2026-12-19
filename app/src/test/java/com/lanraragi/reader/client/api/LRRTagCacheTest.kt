package com.lanraragi.reader.client.api

import com.lanraragi.reader.client.api.*
import com.lanraragi.reader.client.api.data.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [LRRTagCache.suggest] over tags the cache fetched from a MockWebServer LANraragi. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class LRRTagCacheTest {

    private val server = MockWebServer()
    private val client = OkHttpClient()
    private val cache = LRRTagCache { client }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun suggestEmptyKeywordReturnsEmpty() {
        val result = cache.suggest("")
        assertTrue(result.isEmpty())
    }

    @Test
    fun suggestBlankKeywordReturnsEmpty() {
        val result = cache.suggest("   ")
        assertTrue(result.isEmpty())
    }

    @Test
    fun suggestWithEmptyCacheReturnsEmpty() {
        val result = cache.suggest("artist")
        assertTrue(result.isEmpty())
    }

    @Test
    fun clearResetsCacheState() {
        populateCache(listOf(LRRTagStat("artist", "test", 1)))
        cache.clear()
        assertFalse(cache.isPopulated())
        assertTrue(cache.needsRefresh())
    }

    @Test
    fun suggestMatchesTextSubstring() {
        populateCache(
            listOf(
                LRRTagStat("artist", "test_artist", 10),
                LRRTagStat("parody", "my_series", 5)
            )
        )

        val result = cache.suggest("art")
        assertEquals(1, result.size)
        assertEquals("test_artist", result[0].text)
    }

    @Test
    fun suggestMatchesNamespaceColonText() {
        populateCache(
            listOf(
                LRRTagStat("artist", "john", 10),
                LRRTagStat("parody", "john_series", 5)
            )
        )

        val result = cache.suggest("artist:john")
        assertEquals(1, result.size)
        assertEquals("john", result[0].text)
        assertEquals("artist", result[0].namespace)
    }

    @Test
    fun suggestIsCaseInsensitive() {
        populateCache(
            listOf(LRRTagStat("artist", "TestArtist", 10))
        )

        val result = cache.suggest("testartist")
        assertEquals(1, result.size)
    }

    @Test
    fun suggestExcludesDateAddedNamespace() {
        populateCache(
            listOf(
                LRRTagStat("date_added", "1700000", 100),
                LRRTagStat("artist", "some_date_added_fan", 5)
            )
        )

        val result = cache.suggest("date")
        assertEquals(1, result.size)
        assertEquals("artist", result[0].namespace)
    }

    @Test
    fun suggestExcludesSourceNamespace() {
        populateCache(
            listOf(
                LRRTagStat("source", "http://example.com", 50),
                LRRTagStat("parody", "source_material", 5)
            )
        )

        val result = cache.suggest("source")
        assertEquals(1, result.size)
        assertEquals("parody", result[0].namespace)
    }

    @Test
    fun suggestSortsByWeightDescending() {
        populateCache(
            listOf(
                LRRTagStat("artist", "low_weight", 1),
                LRRTagStat("artist", "high_weight", 100),
                LRRTagStat("artist", "mid_weight", 50)
            )
        )

        val result = cache.suggest("weight")
        assertEquals(3, result.size)
        assertEquals("high_weight", result[0].text)
        assertEquals("mid_weight", result[1].text)
        assertEquals("low_weight", result[2].text)
    }

    @Test
    fun suggestRespectsLimit() {
        val tags = (1..30).map { LRRTagStat("artist", "tag_$it", it) }
        populateCache(tags)

        val result = cache.suggest("tag", limit = 5)
        assertEquals(5, result.size)
    }

    @Test
    fun isPopulatedReturnsTrueWhenCacheHasTags() {
        populateCache(listOf(LRRTagStat("artist", "test", 1)))
        assertTrue(cache.isPopulated())
    }

    /** Fills the cache the way the app does: one fetch of the server's tag statistics. */
    private fun populateCache(tags: List<LRRTagStat>) {
        val body = tags.joinToString(",", "[", "]") {
            """{"namespace":"${it.namespace}","text":"${it.text}","weight":${it.weight}}"""
        }
        server.enqueue(MockResponse().setBody(body))
        val fetched = runBlocking { cache.getTags { server.url("/").toString() } }
        assertEquals("the stats fetch must have filled the cache", tags, fetched)
    }
}
