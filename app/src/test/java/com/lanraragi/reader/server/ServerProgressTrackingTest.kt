package com.lanraragi.reader.server

import com.lanraragi.reader.awaitRequest
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * [tracksProgress] asks /api/info only for a server whose progress mode was
 * never observed, records the answer, and trusts the server when it cannot
 * ask: progress PUTs are skipped only on a known clientside-progress server.
 */
class ServerProgressTrackingTest {

    private lateinit var server: MockWebServer
    private lateinit var conn: ServerConnection

    @Before
    fun setUp() {
        ServerCapabilityCache.attachStore(null)
        ServerCapabilityCache.clear()
        server = MockWebServer()
        server.start()
        val client = OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(1, TimeUnit.SECONDS)
            .build()
        conn = ServerConnection(1L, server.url("").toString().removeSuffix("/"), client)
    }

    @After
    fun tearDown() {
        server.shutdown()
        ServerCapabilityCache.clear()
    }

    @Test
    fun unobservedServer_asksOnceAndRecordsTheAnswer() = runTest {
        server.enqueue(MockResponse().setBody("""{"name":"s","version":"0.9.21","server_tracks_progress":false}"""))

        assertEquals(false, tracksProgress(conn))
        assertEquals("/api/info", server.awaitRequest().path)

        assertEquals(false, tracksProgress(conn))
        assertEquals(false, ServerCapabilityCache.tracksProgress(conn.baseUrl))
        assertEquals(1, server.requestCount)
    }

    @Test
    fun fetchFailure_trustsTheServer() = runTest {
        server.enqueue(MockResponse().setResponseCode(401))

        assertEquals(true, tracksProgress(conn))
        assertEquals(null, ServerCapabilityCache.tracksProgress(conn.baseUrl))
    }
}
