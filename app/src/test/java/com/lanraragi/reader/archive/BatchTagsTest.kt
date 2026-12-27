package com.lanraragi.reader.archive

import com.lanraragi.reader.awaitRequest
import com.lanraragi.reader.server.ServerConnection
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException

class BatchTagsTest {
    private val server = ServerConnection(7, "https://source.test", OkHttpClient())
    private val raw = mutableMapOf("a" to "foo, misc:foo, rating:4", "b" to "foo, artist:name", "c" to "other")
    private val written = mutableListOf<String>()
    private val writer = object : TagWriter {
        override suspend fun readRaw(client: OkHttpClient, baseUrl: String, id: String) = raw[id]
        override suspend fun write(client: OkHttpClient, baseUrl: String, id: String, tags: String) {
            assertEquals(server.baseUrl, baseUrl)
            written += id
            raw[id] = tags
            if (id == "a") throw IOException("Reply lost")
        }
    }
    private val batch = BatchTags(writer) { assertEquals(7L, it); server }
    private val change = TagChange("foo", "bar")

    @Test
    fun editedProfileUrlNeverReceivesAnEarlierPreview() = runBlocking {
        var resolved = server
        val edits = BatchTags(writer) { resolved }
        val opened = edits.read(7, listOf("a"))
        resolved = server.copy(baseUrl = "https://another.test")
        assertEquals(TagOutcome.FAILED, edits.preview(opened, change)["a"])
        assertEquals(TagOutcome.FAILED, edits.apply(opened, change)["a"])
        assertTrue(written.isEmpty())
    }

    @Test
    fun previewRequiresFreshReadAndFreezesTargetConflicts() = runBlocking {
        val opened = batch.read(7, listOf("a", "b", "c"))
        raw["a"] = "bar"
        raw.remove("b")
        val preview = batch.preview(opened, change)
        assertEquals(listOf(TagOutcome.CONFLICT, TagOutcome.FAILED, TagOutcome.UNCHANGED), preview.values.toList())
        assertTrue(written.isEmpty())
    }

    @Test
    fun freshDeltaPreservesMiscAndRatingsAndReconcilesMissingReply() = runBlocking {
        val snapshot = batch.read(7, raw.keys.toList() + "d")
        assertEquals(2, snapshot.counts["foo"])
        assertEquals(1, snapshot.counts["misc:foo"])
        raw["a"] = raw.getValue("a") + ", fresh"
        raw["b"] = "artist:name"
        val results = batch.apply(snapshot, change)
        assertEquals(listOf(TagOutcome.CHANGED, TagOutcome.CONFLICT, TagOutcome.UNCHANGED, TagOutcome.FAILED), results.values.toList())
        assertEquals(listOf("a"), written)
        assertEquals(setOf("misc:foo", "rating:4", "bar", "fresh"), raw.getValue("a").split(", ").toSet())
    }

    @Test
    fun invalidOrProtectedOperandsFailClosed() {
        for (tag in listOf("Rating:4", "source:url", " date_added :42", "timestamp:1", "x,y", "artist:", "artist : foo", "artist: foo", "   ")) {
            assertThrows(IllegalArgumentException::class.java) { TagChange(tag, "good") }
            assertThrows(IllegalArgumentException::class.java) { TagChange("good", tag) }
        }
        assertThrows(IllegalArgumentException::class.java) { TagChange(null, null) }
    }

    @Test
    fun lostReadAndCancellationNeverOverwrite() = runBlocking {
        val snapshot = batch.read(7, raw.keys.toList())
        raw.remove("a")
        val results = batch.apply(snapshot, TagChange(null, "x"), cancelled = { written.isNotEmpty() })
        assertEquals(listOf(TagOutcome.FAILED, TagOutcome.CHANGED, TagOutcome.UNSTARTED), results.values.toList())
        assertEquals(listOf("b"), written)
        assertEquals("foo, artist:name, x", raw["b"])
    }

    @Test
    fun rawMetadataMustContainTagsAndMatchTarget() = runBlocking {
        okhttp3.mockwebserver.MockWebServer().use { mock ->
            val id = "b".repeat(40)
            val tank = "TANK_0000000001"
            val conn = ServerConnection(7, mock.url("/").toString(), server.client)
            val archives = BatchTags(ArchiveTagWriter) { conn }
            val tanks = BatchTags(com.lanraragi.reader.tankoubon.TankTagWriter) { conn }
            fun reply(json: String) = mock.enqueue(okhttp3.mockwebserver.MockResponse().setBody(json))
            for (body in listOf("""{"arcid":"$id"}""", """{"arcid":"other","tags":"a"}""", """{"arcid":"$id","tags":5}""")) {
                reply(body)
                assertNull(archives.read(7, listOf(id)).rows[id])
                assertEquals("GET", mock.awaitRequest().method)
            }
            reply("""{"arcid":"$id","tags":""}""")
            assertEquals(emptyList<String>(), archives.read(7, listOf(id)).rows[id])
            mock.awaitRequest()
            reply("""{"result":{"id":"other","tags":"foo"}}""")
            assertNull(tanks.read(7, listOf(tank)).rows[tank])
            mock.awaitRequest()
            repeat(2) { reply("""{"result":{"id":"$tank","archives":["$id"],"tags":"foo"}}""") }
            reply("{}")
            assertEquals(TagOutcome.CHANGED, tanks.apply(tanks.read(7, listOf(tank)), change)[tank])
            repeat(2) { assertEquals("GET", mock.awaitRequest().method) }
            val put = mock.awaitRequest()
            assertEquals("PUT", put.method)
            assertEquals("""{"metadata":{"tags":"bar"}}""", put.body.readUtf8())
        }
    }
}
