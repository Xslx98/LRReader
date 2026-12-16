package com.lanraragi.reader.stats

import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRTagCache
import com.lanraragi.reader.server.ServerCapabilityCache
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** [LibraryStatsSource] against a MockWebServer LANraragi. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class LibraryStatsSourceTest {

    private val server = MockWebServer()
    private val answers = mutableMapOf<String, String>()
    private lateinit var conn: ServerConnection
    private val source = LibraryStatsSource()

    @Before
    fun setUp() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                answers[request.requestUrl!!.encodedPath]?.let { MockResponse().setBody(it) }
                    ?: MockResponse().setResponseCode(500)
        }
        server.start()
        val client = OkHttpClient()
        ServiceRegistry.initializeForTest(network = stubNetworkModule(client))
        conn = ServerConnection(1, server.url("").toString().removeSuffix("/"), client)
        LRRTagCache.clear()
        ServerCapabilityCache.clear()
    }

    @After
    fun tearDown() {
        LRRTagCache.clear()
        ServerCapabilityCache.clear()
        server.shutdown()
    }

    @Test
    fun `the tags leave out what the server's admin excludes`() = runBlocking {
        answers["/api/info"] = """{"name":"LRR","version":"0.9.82","excluded_namespaces":["studio"]}"""
        answers["/api/database/stats"] =
            """[{"namespace":"artist","text":"john","weight":3},{"namespace":"studio","text":"x","weight":9},""" +
            """{"namespace":"","text":"full color","weight":2}]"""

        assertEquals(listOf("artist", ""), source.tags(conn, force = false).map { it.namespace })
    }

    @Test
    fun `the coverage is the untagged archives out of all`() = runBlocking {
        answers["/api/search"] = """{"data":[],"draw":0,"recordsFiltered":7,"recordsTotal":40}"""

        assertEquals(TagCoverage(total = 40, lacking = 7), source.coverage(conn))
        assertEquals("true", server.takeRequest().requestUrl!!.queryParameter("untaggedonly"))
    }

    @Test
    fun `no answer is no coverage`() = runBlocking {
        assertNull(source.coverage(conn))
    }
}
