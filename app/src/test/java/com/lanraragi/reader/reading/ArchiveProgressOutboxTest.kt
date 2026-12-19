package com.lanraragi.reader.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.server.ServerCapabilityCache
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Audit 2026-10-04 C20: a single-archive progress PUT that fails is kept and
 * pushed later, unless another device has read the archive since.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class ArchiveProgressOutboxTest {

    private val base = "http://192.168.1.10:3000"
    private var now = 1_000_000L
    private val puts = mutableListOf<Triple<String, String, Int>>()

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences("outbox_test", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        ArchiveProgressOutbox.installForTesting(prefs)
        ArchiveProgressOutbox.clockSeconds = { now }
    }

    @After
    fun tearDown() {
        ArchiveProgressOutbox.installForTesting(null)
        ArchiveProgressOutbox.clockSeconds = { System.currentTimeMillis() / 1000L }
    }

    private suspend fun flushWith(serverLastRead: Long) = ArchiveProgressOutbox.flush(
        fetch = { _, _ -> ArchiveProgressOutbox.ServerProgress(serverLastRead) },
        put = { b, a, p -> puts += Triple(b, a, p) },
    )

    @Test
    fun `failed put is recorded and a later success clears it`() = runBlocking {
        val failure = runCatching {
            ArchiveProgressOutbox.tracked(base, "arc", 41) { throw IOException("offline") }
        }
        assertTrue("the failure must reach the caller", failure.exceptionOrNull() is IOException)
        assertEquals(listOf(ArchiveProgressOutbox.Entry(base, "arc", 41, now)), ArchiveProgressOutbox.entries())

        ArchiveProgressOutbox.tracked(base, "arc", 41) {}

        assertTrue(ArchiveProgressOutbox.entries().isEmpty())
    }

    /** Audit 2026-10-06 C20: a blip fails page 10, pages 11-15 go through, the network returns. */
    @Test
    fun `a newer success drops an older pending page so a flush cannot rewind the server`() = runBlocking {
        runCatching { ArchiveProgressOutbox.tracked(base, "arc", 10) { throw IOException("blip") } }
        for (page in 11..15) {
            now += 5
            ArchiveProgressOutbox.tracked(base, "arc", page) {}
        }

        assertTrue(ArchiveProgressOutbox.entries().isEmpty())
        flushWith(serverLastRead = now)
        assertTrue("page 10 must not be pushed over page 15", puts.isEmpty())
    }

    @Test
    fun `an older put completing late keeps the newer pending page`() = runBlocking {
        ArchiveProgressOutbox.tracked(base, "arc", 41) {
            // While page 41's PUT is in flight, page 50 is read and its PUT fails.
            now += 10
            ArchiveProgressOutbox.markPending(base, "arc", 50)
        }

        assertEquals(listOf(ArchiveProgressOutbox.Entry(base, "arc", 50, now)), ArchiveProgressOutbox.entries())
    }

    @Test
    fun `a success in the same second as the failure supersedes it`() = runBlocking {
        runCatching { ArchiveProgressOutbox.tracked(base, "arc", 10) { throw IOException("blip") } }

        ArchiveProgressOutbox.tracked(base, "arc", 11) {}

        assertTrue(ArchiveProgressOutbox.entries().isEmpty())
    }

    @Test
    fun `flush pushes the pending page when the server is not newer`() = runBlocking {
        ArchiveProgressOutbox.markPending(base, "arc", 41)

        flushWith(serverLastRead = now - 3_600)

        assertEquals(listOf(Triple(base, "arc", 42)), puts)
        assertTrue(ArchiveProgressOutbox.entries().isEmpty())
    }

    @Test
    fun `flush drops the page when another device read later`() = runBlocking {
        ArchiveProgressOutbox.markPending(base, "arc", 41)

        flushWith(serverLastRead = now + 3_600)

        assertTrue(puts.isEmpty())
        assertTrue(ArchiveProgressOutbox.entries().isEmpty())
    }

    @Test
    fun `network failure keeps the entry, a 4xx drops it`() = runBlocking {
        ArchiveProgressOutbox.markPending(base, "kept", 1)
        ArchiveProgressOutbox.markPending(base, "gone", 2)

        ArchiveProgressOutbox.flush(
            fetch = { _, arcid ->
                if (arcid == "gone") throw LRRHttpException(400) else throw IOException("down")
            },
            put = { _, _, _ -> },
        )

        assertEquals(listOf("kept"), ArchiveProgressOutbox.entries().map { it.arcid })
    }

    /**
     * Audit 2026-10-06c REL-02: without a stored key (credential reset, a
     * restore) the GET passes unauthenticated and only the PUT is refused;
     * that progress must survive until the key is back.
     */
    @Test
    fun `auth and transient 4xx keep the entry, a permanent 4xx drops it`() = runBlocking {
        val kept = listOf(401, 403, 408, 423, 429)
        val dropped = listOf(400, 404, 410)
        (kept + dropped).forEach { ArchiveProgressOutbox.markPending(base, "arc$it", 1) }

        ArchiveProgressOutbox.flush(
            fetch = { _, _ -> ArchiveProgressOutbox.ServerProgress(0L) },
            put = { _, arcid, _ -> throw LRRHttpException(arcid.removePrefix("arc").toInt()) },
        )

        assertEquals(kept.map { "arc$it" }.toSet(), ArchiveProgressOutbox.entries().map { it.arcid }.toSet())
    }

    @Test
    fun `an entry kept on 401 is pushed once the key is back`() = runBlocking {
        ArchiveProgressOutbox.markPending(base, "arc", 4)
        ArchiveProgressOutbox.flush(
            fetch = { _, _ -> ArchiveProgressOutbox.ServerProgress(0L) },
            put = { _, _, _ -> throw LRRHttpException(401) },
        )

        flushWith(serverLastRead = 0L)

        assertEquals(listOf(Triple(base, "arc", 5)), puts)
        assertTrue(ArchiveProgressOutbox.entries().isEmpty())
    }

    @Test
    fun `a page queued while a flush pushes an older one survives that flush`() = runBlocking {
        ArchiveProgressOutbox.markPending(base, "arc", 41)

        ArchiveProgressOutbox.flush(
            fetch = { _, _ -> ArchiveProgressOutbox.ServerProgress(0L) },
            put = { b, a, p ->
                puts += Triple(b, a, p)
                // While page 41 is on its way, the reader shows page 50 and its own PUT fails.
                now += 10
                ArchiveProgressOutbox.markPending(base, "arc", 50)
            },
        )

        assertEquals(listOf(Triple(base, "arc", 42)), puts)
        assertEquals(listOf(ArchiveProgressOutbox.Entry(base, "arc", 50, now)), ArchiveProgressOutbox.entries())
    }

    @Test
    fun `a page queued while a flush is refused for good survives that flush`() = runBlocking {
        ArchiveProgressOutbox.markPending(base, "arc", 41)

        ArchiveProgressOutbox.flush(
            fetch = { _, _ ->
                now += 10
                ArchiveProgressOutbox.markPending(base, "arc", 50)
                throw LRRHttpException(400)
            },
            put = { _, _, _ -> },
        )

        assertEquals(listOf(ArchiveProgressOutbox.Entry(base, "arc", 50, now)), ArchiveProgressOutbox.entries())
    }

    @Test
    fun `shouldPush tolerates clock skew within the grace window`() {
        val grace = ReadingProgressReconciler.CLOCK_SKEW_GRACE_SECONDS
        assertTrue(ArchiveProgressOutbox.shouldPush(readAtSeconds = 1000, serverLastReadSeconds = 1000 + grace))
        assertFalse(ArchiveProgressOutbox.shouldPush(readAtSeconds = 1000, serverLastReadSeconds = 1001 + grace))
    }

    @Test
    fun `dropServer removes only that server's pending pages`() {
        ArchiveProgressOutbox.markPending(base, "arc", 4)
        ArchiveProgressOutbox.markPending("http://other", "arc", 9)

        ArchiveProgressOutbox.dropServer(base)

        assertEquals(listOf("http://other"), ArchiveProgressOutbox.entries().map { it.baseUrl })
    }

    /** The capability check moved out of the API: the production flush must still skip the PUT. */
    @Test
    fun `flushing to a clientside-progress server sends no put`() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val url = server.url("").toString().removeSuffix("/")
            val arcid = "a".repeat(40)
            val client = OkHttpClient.Builder().readTimeout(2, TimeUnit.SECONDS).build()
            ServiceRegistry.initializeForTest(network = stubNetworkModule(client))
            ServerCapabilityCache.setTracksProgress(url, false)
            runCatching { ArchiveProgressOutbox.tracked(url, arcid, 41) { throw IOException("offline") } }
            server.enqueue(MockResponse().setBody("""{"arcid":"$arcid","title":"t","lastreadtime":0}"""))

            ArchiveProgressOutbox.flushToServers()

            assertEquals(1, server.requestCount)
            assertEquals("GET", server.takeRequest(2, TimeUnit.SECONDS)!!.method)
        } finally {
            ServerCapabilityCache.clear()
            ServiceRegistry.initializeForTest(coroutine = null)
            server.shutdown()
        }
    }
}
