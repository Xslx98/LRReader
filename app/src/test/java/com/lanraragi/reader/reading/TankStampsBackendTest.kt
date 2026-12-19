package com.lanraragi.reader.reading

import com.lanraragi.reader.domain.ReaderStamp
import com.lanraragi.reader.reading.ReaderServerHarness.Companion.PROFILE
import com.lanraragi.reader.reading.ReaderServerHarness.Companion.arcid
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Stamps in a tank read as one book ([TankStampsBackend]): the reader counts
 * pages across the whole tank, the server keeps stamps per member archive
 * and that archive's own 1-based page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class TankStampsBackendTest {

    @get:Rule
    internal val harness = ReaderServerHarness()

    private val first = arcid(1)
    private val second = arcid(2)

    /** Members of 3 and 4 pages: tank pages 1..3 and 4..7. */
    private val backend by lazy {
        val seed = TankSessionSeed(
            ReaderServerHarness.tankId(41), "Saga", PROFILE,
            listOf(TankMemberSeed(first, "One", 3), TankMemberSeed(second, "Two", 4)),
        )
        TankStampsBackend(TankGalleryProvider(harness.context, seed), PROFILE)
    }

    @Test
    fun `a stamp on a member's first page is added to that member's page 1`() = runBlocking {
        harness.route("PUT", "/api/archives/$second/stamps/1", """{"stamp_id":"STAMPS_1_17","success":1}""")

        val id = backend.add(page1 = 4, content = "note", position = "10,20")

        assertEquals("STAMPS_1_17", id)
        assertEquals(listOf("PUT /api/archives/$second/stamps/1?content=note&position=10%2C20"), harness.requests.toList())
    }

    @Test
    fun `the stamps of a tank page are read from its member's own page`() = runBlocking {
        harness.route(
            "GET", "/api/archives/$second/stamps/3",
            """{"result":[{"id":"STAMPS_3_5","position":"1,2","content":"third page of two"}]}""",
        )

        assertEquals(listOf(ReaderStamp("STAMPS_3_5", "1,2", "third page of two")), backend.stampsByPage(6))
        assertEquals("a page past the end has none", emptyList<ReaderStamp>(), backend.stampsByPage(8))
        assertEquals(listOf("GET /api/archives/$second/stamps/3"), harness.requests.toList())
    }

    @Test
    fun `the stamped pages of every member come back as tank pages`() = runBlocking {
        harness.route("GET", "/api/archives/$first/stamps", """{"result":["2"]}""")
        harness.route("GET", "/api/archives/$second/stamps", """{"result":["1","4"]}""")

        assertEquals(listOf(2, 4, 7), backend.stampedPages())
    }
}
