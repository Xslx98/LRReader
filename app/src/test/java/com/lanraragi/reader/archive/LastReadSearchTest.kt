package com.lanraragi.reader.archive

import com.lanraragi.reader.client.api.data.LRRArchive
import com.lanraragi.reader.client.api.data.LRRSearchResult
import com.lanraragi.reader.server.ServerCapabilityCache
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Which filter [LastReadSearch] sends, request by request. */
class LastReadSearchTest {

    private val sent = mutableListOf<String?>()

    @Before
    fun setUp() = ServerCapabilityCache.clear()

    @After
    fun tearDown() = ServerCapabilityCache.clear()

    private fun row(id: String, lastread: Long) = LRRArchive().apply {
        arcid = id
        lastreadtime = lastread
    }

    private fun result(vararg rows: LRRArchive) = LRRSearchResult().apply { data = rows.toList() }

    private val read = row("a".repeat(40), 1_700_000_000L)
    private val unread = row("b".repeat(40), 0L)

    private suspend fun search(
        filter: String? = null,
        sortby: String? = "lastread",
        baseUrl: String = URL,
        answer: (String?) -> LRRSearchResult,
    ) = LastReadSearch.search(baseUrl, filter, sortby) {
        sent += it
        answer(it)
    }

    /** A server with upstream #1740: unread rows stay unless the filter drops them. */
    private fun newServer(filter: String?) =
        if (filter.orEmpty().startsWith("lastread:>0")) result(read) else result(read, unread)

    @Test
    fun serverThatDropsUnreadItself_neverSeesTheFilter() = runTest {
        repeat(2) { assertEquals(listOf(read), search { result(read) }.data) }

        assertEquals(listOf(null, null), sent)
    }

    @Test
    fun emptyResult_provesNothing() = runTest {
        search { result() }

        assertEquals(listOf<String?>(null), sent)
        assertFalse(ServerCapabilityCache.hasLastReadFilter(URL))
    }

    @Test
    fun unreadArchive_isAskedForAgainWithTheFilter_andRemembered() = runTest {
        assertEquals(listOf(read), search(answer = ::newServer).data)
        assertEquals(listOf(read), search(answer = ::newServer).data)

        assertEquals(listOf(null, "lastread:>0", "lastread:>0"), sent)
    }

    @Test
    fun theProofCountsForThatServerOnly() = runTest {
        search(answer = ::newServer)
        sent.clear()

        search(baseUrl = "http://other") { result(read) }

        assertEquals(listOf<String?>(null), sent)
    }

    @Test
    fun theUsersFilterFollowsOurs() = runTest {
        search(filter = "artist:alice$,\"open quote", answer = ::newServer)

        assertEquals(listOf("artist:alice$,\"open quote", "lastread:>0,artist:alice$,\"open quote"), sent)
    }

    @Test
    fun tankWithNoReadTime_isNoProof() = runTest {
        val tank = row("TANK_1688616437", 0L)

        assertEquals(listOf(read, tank), search { result(read, tank) }.data)

        assertEquals(listOf<String?>(null), sent)
    }

    @Test
    fun otherSorts_areLeftAlone_evenOnAServerWithTheFilter() = runTest {
        ServerCapabilityCache.setHasLastReadFilter(URL)

        assertEquals(listOf(read, unread), search(sortby = "title") { result(read, unread) }.data)
        search(sortby = null) { result(unread) }

        assertEquals(listOf<String?>(null, null), sent)
    }

    @Test
    fun forget_dropsTheProof() {
        ServerCapabilityCache.setHasLastReadFilter(URL)
        assertTrue(ServerCapabilityCache.hasLastReadFilter(URL))

        ServerCapabilityCache.forget(URL)

        assertFalse(ServerCapabilityCache.hasLastReadFilter(URL))
    }

    private companion object {
        const val URL = "http://server"
    }
}
