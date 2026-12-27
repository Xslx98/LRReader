package com.lanraragi.reader.tankoubon

import com.lanraragi.reader.domain.Tankoubon
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.testArchive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test

class TankGapsTest {
    @Test
    fun candidatesPreferSharedArtistAndExcludeMembersAndDifferentSeries() {
        val artist = mapOf("artist" to listOf("X"))
        val a = testArchive("1", "Story Ch 1", artist)
        val gap = analyze(a.title, "Story Ch 3").gaps.single()
        val b = a.copy(arcid = "2", title = "Story Ch 2")
        val hits = TankGaps.rank(gap, listOf(a), listOf(
            b.copy(arcid = "3", tags = emptyMap()), b.copy(arcid = "1"), b.copy(title = "Other Ch 2"),
            b, b.copy(arcid = "4", title = "Story Vol 2"), b,
        ))
        assertEquals(listOf("2", "3"), hits.map { it.first.arcid })
        assertEquals("X", hits.first().second)
    }

    @Test
    fun rechecksServerAndMembershipForEachAppendAndConfirmsAmbiguousSuccess() = runTest {
        val conn = ServerConnection(1L, "http://source/", OkHttpClient())
        var members = listOf("2", "1")
        val calls = mutableListOf<String>()
        val recovered = mutableListOf<String>()
        val service = GapSearch(
            resolve = { conn },
            read = { _, id -> Tankoubon(id, archives = members) },
            recovered = { _, _, id -> recovered += id },
            append = { _, tank, id ->
                assertEquals(members, tank.archives)
                calls += id
                if (id == "3") members += id
                error("lost response")
            },
        )
        val items = listOf("1", "3", "4").map { testArchive(it) }
        assertEquals(listOf("4"), service.add(conn, "tank", items).map { it.arcid })
        assertEquals(listOf("3", "4"), calls)
        assertEquals(listOf("3"), recovered)
        assertEquals(items, service.add(conn.copy(baseUrl = "other"), "tank", items))
        assertEquals(2, calls.size)
    }

    @Test
    fun confirmedAdditionFinishesAfterTheScreenCloses() = runTest {
        val conn = ServerConnection(1L, "http://source/", OkHttpClient())
        val started = CompletableDeferred<Unit>()
        val proceed = CompletableDeferred<Unit>()
        val completed = CompletableDeferred<Unit>()
        val service = GapSearch(
            resolve = { conn },
            read = { _, id -> Tankoubon(id) },
            append = { _, _, _ ->
                started.complete(Unit)
                proceed.await()
                completed.complete(Unit)
            },
        )
        val owner = this
        val screen = launch { service.confirm(conn, "tank", listOf(testArchive("1")), owner).await() }
        started.await()
        screen.cancel()
        proceed.complete(Unit)
        completed.await()
    }

    @Test
    fun searchesRawPagesOnBoundServerAndExcludesConcurrentAdditions() = runTest {
        MockWebServer().use { server ->
            val ids = listOf("a".repeat(40), "b".repeat(40))
            for (id in ids) {
                val row = """{"arcid":"$id","title":"Story Ch 2","tags":"","isnew":"false","pagecount":2,"progress":0,"extension":"zip","filename":"x.zip","lastreadtime":0}"""
                server.enqueue(MockResponse().setBody("""{"data":[$row],"draw":1,"recordsFiltered":2,"recordsTotal":2}"""))
            }
            val conn = ServerConnection(7, server.url("").toString().trimEnd('/'), OkHttpClient())
            val service = GapSearch(
                resolve = { conn },
                read = { _, id -> Tankoubon(id, archives = ids.take(1)) },
            )
            val gap = analyze("Story Ch 1", "Story Ch 3").gaps.single()
            val hit = service.search(conn, "tank", gap, emptyList()).single().first
            assertEquals(ids.last(), hit.arcid)
            assertEquals(7L, hit.serverProfileId)
            assertEquals(2, server.requestCount)
        }
    }

    private fun analyze(vararg titles: String) = TankGaps.analyze(titles.toList())
    private fun missing(vararg titles: String) = analyze(*titles).gaps.map { it.number }

    @Test
    fun infersOnlyHolesBetweenComparableMarkedEntries() {
        assertEquals(listOf(2), missing("Story Ch. 01", "Story Chapter 3"))
        assertEquals(listOf(6), missing("物語 第一～五話", "物語 第７话"))
        assertEquals("vol", analyze("Story Vol.1", "Story Volume 3").gaps.single().unit)
        assertEquals(listOf(6), missing("Story Vol.1–5", "Story Volume 7"))
        assertTrue(missing("Story Ch 1", "Story Ch 1.5", "Story Ch 2").isEmpty())
        assertTrue(missing("Story Ch 5", "Story Ch 6").isEmpty())
        assertTrue(missing("Story Vol.1", "Story Ch 3", "Other Ch 5").isEmpty())
        assertTrue(missing("Story Vol.1 Ch 1", "Story Vol.2 Ch 3").isEmpty())
    }

    @Test
    fun ambiguousOrExcessiveNumbersCannotInventHoles() {
        assertTrue(missing("Title 1", "Title 3", "Book #2020", "Book #2023").isEmpty())
        assertTrue(missing("Story Ch 1", "Story Ch 100000000000000000", "Story Ch 3-9999999999").isEmpty())
        assertTrue(missing("Story Ch 1", "Story Ch 999").isEmpty())
        assertTrue(missing("Story Ch 1", "Story Ch 3.5").isEmpty())
        assertTrue(missing("Story Ch 1", "Story Ch 3 extra").isEmpty())
    }

    @Test
    fun partsComplementAndRevisionsOverlap() {
        assertEquals(listOf(2), missing("Story Ch 1 (上)", "Story Ch 1 (下)", "Story Ch 3"))
        assertEquals(listOf(2), missing("Story Ch 1 (前篇)", "Story Ch 1 (后篇)", "Story Ch 3"))
        assertTrue(analyze("作品 第1話 (前篇)", "作品 第1話 【後編】").unknown.isEmpty())
        assertTrue(analyze("作品 第1話 上", "作品 第1話 下").duplicates.isEmpty())
        val result = analyze("作品 第1-3話", "作品 第2話 修正版", "作品 番外", "未整理")
        assertEquals(listOf(1), result.duplicates)
        assertEquals(listOf(2), result.extras)
        assertEquals(listOf(3), result.unknown)
    }
}
