package com.lanraragi.reader.tankoubon

import com.lanraragi.reader.containedTestScope
import com.lanraragi.reader.server.ServerConnection
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * [TankMemberPlacement] (owner decision 2026-11-29): just-appended members of
 * a tank that was in title order are slotted in with one whole-list PUT and
 * the remembered cover choice is put back twice; a hand-ordered tank, or one
 * already in place, gets no write.
 */
class TankMemberPlacementTest {

    private val tankId = "TANK_1700000001"
    private val e1 = "1".repeat(40)
    private val e2 = "2".repeat(40)
    private val e3 = "3".repeat(40)
    private val e4 = "4".repeat(40)
    private val titles = mapOf(e1 to "作品 第1话", e2 to "作品 第2话", e3 to "作品 第3话", e4 to "作品 第4话")

    private lateinit var server: MockWebServer
    private lateinit var conn: ServerConnection
    private val requests = CopyOnWriteArrayList<Pair<String, String>>()
    private val scope = containedTestScope()

    /** The tank's member order as the server returns it. */
    @Volatile
    private var serverOrder: List<String> = emptyList()

    private val choices = TankCoverChoiceStore(
        object : TankCoverChoiceStore.Storage {
            private var value: String? = null
            override fun read(): String? = value
            override fun write(value: String?) {
                this.value = value
            }
        }
    )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                requests.add("${request.method} $path" to request.body.readUtf8())
                return when {
                    request.method == "HEAD" -> MockResponse()
                    request.method == "GET" && path.endsWith("/full?page=-1") -> MockResponse().setBody(fullJson())
                    else -> MockResponse().setBody("""{"success":1}""")
                }
            }
        }
        server.start()
        val client = OkHttpClient.Builder().connectTimeout(1, TimeUnit.SECONDS).readTimeout(1, TimeUnit.SECONDS).build()
        conn = ServerConnection(7L, server.url("").toString().removeSuffix("/"), client)
    }

    @After
    fun tearDown() {
        scope.cancel()
        server.shutdown()
    }

    private fun fullJson(): String {
        val data = serverOrder.joinToString(",") { id ->
            """{"arcid":"$id","title":"${titles.getValue(id)}","tags":"","pagecount":10,"progress":0,""" +
                """"lastreadtime":0,"isnew":"false","extension":"zip","filename":"$id.zip","summary":""}"""
        }
        val ids = serverOrder.joinToString(",") { "\"$it\"" }
        return """{"result":{"id":"$tankId","name":"作品","summary":null,"tags":"","progress":0,""" +
            """"archives":[$ids],"full_data":[$data]},"total":${serverOrder.size},"filtered":${serverOrder.size}}"""
    }

    private fun placement() = TankMemberPlacement(choices, scope, reapplyDelayMs = 0)

    private fun writes() = requests.filter { it.first.startsWith("PUT") }

    @Test
    fun sortedTank_slotsTheAddedMemberIn_andPutsTheCoverChoiceBack() = runTest {
        serverOrder = listOf(e1, e2, e4, e3)
        choices.put(tankId, TankCoverChoiceStore.Choice(e2, page0 = 4, profileId = 7L))

        assertTrue(placement().placeAdded(conn, tankId, listOf(e3)))

        val order = writes().first()
        assertEquals("PUT /api/tankoubons/$tankId", order.first)
        assertEquals("""{"archives":["$e1","$e2","$e3","$e4"]}""", order.second)
        // e2 is second (10 pages before it), its page0 4 → global page 15; once now, once after the delay.
        withContext(Dispatchers.Default) {
            withTimeout(10_000) { scope.coroutineContext.job.children.toList().joinAll() }
        }
        assertEquals(List(2) { "PUT /api/tankoubons/$tankId/thumbnail?page=15" }, writes().drop(1).map { it.first })
    }

    @Test
    fun handOrderedTank_keepsTheAppendedOrder() = runTest {
        serverOrder = listOf(e2, e1, e3)

        assertFalse(placement().placeAdded(conn, tankId, listOf(e3)))

        assertTrue(writes().toString(), writes().isEmpty())
    }

    @Test
    fun alreadyInPlace_writesNothing() = runTest {
        serverOrder = listOf(e1, e2, e3)

        assertTrue(placement().placeAdded(conn, tankId, listOf(e3)))

        assertTrue(writes().toString(), writes().isEmpty())
    }
}
