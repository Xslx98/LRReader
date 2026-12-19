package com.lanraragi.reader.reading

import com.lanraragi.reader.server.ServerCapabilityCache
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

/**
 * "Next archive" from a list that hides completed archives. The server here
 * filters and pages like LANraragi does: `hidecompleted=true` drops every
 * archive whose progress reached its page count, and `start` counts rows of
 * the filtered result.
 */
class NextArchiveHideCompletedTest {

    private lateinit var server: MockWebServer
    private lateinit var baseUrl: String
    private lateinit var resolver: NextArchiveResolver

    /**
     * Library order; an archive is complete while its number is in [completed].
     * Numbers from [FIRST_TANK] up are Tankoubon rows.
     */
    private val library = (0 until LIBRARY_SIZE).toMutableList()
    private val completed = mutableSetOf<Int>()

    @Before
    fun setUp() {
        ReadingContextStore.clear()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = search(request)
        }
        server.start()
        baseUrl = server.url("").toString().removeSuffix("/")
        val client = OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(1, TimeUnit.SECONDS)
            .build()
        resolver = NextArchiveResolver(client)
    }

    @After
    fun tearDown() {
        try { server.shutdown() } catch (ignored: Exception) { }
        ServerCapabilityCache.clear()
    }

    private fun search(request: RecordedRequest): MockResponse {
        if (request.method == "HEAD") return MockResponse()
        val url = request.requestUrl!!
        val hide = url.queryParameter("hidecompleted") == "true"
        val start = url.queryParameter("start")?.toInt() ?: 0
        val rows = library.filter { !hide || it !in completed }
        val items = rows.drop(start).take(SERVER_PAGE).joinToString(",") { n ->
            val progress = if (n in completed) PAGES else 0
            """{"arcid":"${arcid(n)}","title":"t$n","tags":"","isnew":"false","extension":"zip",""" +
                """"filename":"f","pagecount":$PAGES,"progress":$progress,"lastreadtime":0}"""
        }
        return MockResponse().setBody(
            """{"data":[$items],"draw":0,"recordsFiltered":${rows.size},"recordsTotal":${library.size}}"""
        )
    }

    private fun arcid(n: Int) =
        if (n >= FIRST_TANK) "TANK_" + n.toString().padStart(10, '0') else n.toString(16).padStart(40, '0')

    /** The rows the browse list shows, in order. */
    private fun shownRows(hide: Boolean) = library.filter { !hide || it !in completed }

    /** Opens archive [n] from the browse list, as a tap on its row does. */
    private fun open(n: Int, hide: Boolean, rowBeforeKnown: Boolean = true) {
        ReadingContextStore.publish(
            ReadingContext.OnlineSearch(
                sourceProfileId = 7L, sourceBaseUrl = baseUrl,
                filter = null, category = null, sortby = "title", order = "asc",
                newonly = false, untaggedonly = false,
                anchorArcid = arcid(n), anchorIndex = shownRows(hide).indexOf(n),
                hideCompleted = hide,
                precedingArcid = shownRows(hide).getOrNull(shownRows(hide).indexOf(n) - 1)?.let(::arcid)
                    .takeIf { rowBeforeKnown },
            )
        )
    }

    /** Asks for the archive after [current] and moves the reader on to it. */
    private suspend fun next(current: Int): Int {
        val result = resolver.resolve(arcid(current)) as NextArchiveResolver.NextResult.Next
        ReadingContextStore.advance(result.advanced)
        return result.archive.arcid.toInt(16)
    }

    @Test
    fun `a completed archive the list hid is not offered as next`() = runTest {
        completed += 4
        open(3, hide = true)

        assertEquals(5, next(3))
    }

    @Test
    fun `many hidden archives before the opened one do not send next backwards`() = runTest {
        // More than a server page of them, so the opened row's position in the
        // list lies a whole page before its position in the full library.
        completed += 0..5
        open(8, hide = true)

        assertEquals(9, next(8))
    }

    @Test
    fun `finishing each archive walks the hidden list in order`() = runTest {
        completed += 4
        open(3, hide = true)

        completed += 3 // read to the end: the server now hides it too
        assertEquals(5, next(3))
        completed += 5
        assertEquals(6, next(5))
        // ... and without finishing this one.
        assertEquals(7, next(6))
    }

    // The reader asks for "next" on the last page, while the progress that
    // completes the archive is still on its way to the server.

    @Test
    fun `an archive completed after its next was found does not make the walk skip one`() = runTest {
        open(3, hide = true)

        assertEquals(4, next(3)) // answered while 3 was still listed
        completed += 3
        completed += 4
        assertEquals(5, next(4))
        completed += 5
        assertEquals(6, next(5))
    }

    @Test
    fun `an archive that stays unfinished does not make the walk repeat one`() = runTest {
        open(3, hide = true)

        assertEquals(4, next(3)) // 3 never completes (progress not saved)
        completed += 4
        assertEquals(5, next(4))
    }

    @Test
    fun `two late completions then an early one do not make the walk skip one`() = runTest {
        open(3, hide = true)

        assertEquals(4, next(3))
        completed += 3
        assertEquals(5, next(4)) // 4 is the last row of the window before
        completed += 4
        completed += 5
        assertEquals(6, next(5))
    }

    @Test
    fun `the walk keeps the list order in every order the progress race can take`() = runTest {
        // From the middle of the list, so the windows start past the first
        // server page. Bit n of the pattern: hop n's progress lands early.
        val first = 6
        val hops = LIBRARY_SIZE - 1 - first
        for (pattern in 0 until (1 shl hops)) {
            completed.clear()
            open(first, hide = true)
            for (hop in 0 until hops) {
                val current = first + hop
                val early = pattern and (1 shl hop) != 0
                if (early) completed += current
                assertEquals("pattern $pattern, after $current", current + 1, next(current))
                completed += current
            }
        }
    }

    @Test
    fun `the row before the opened one was completed elsewhere too`() = runTest {
        open(5, hide = true)

        completed += 4
        completed += 5
        assertEquals(6, next(5))
    }

    // Changes that do not come from this reader.

    @Test
    fun `an earlier archive finished on another device between two hops does not make the walk skip one`() = runTest {
        open(6, hide = true)

        completed += 6
        assertEquals(7, next(6))
        completed += 2
        completed += 7
        assertEquals(8, next(7))
    }

    @Test
    fun `a server page of new archives before the opened one does not send next backwards`() = runTest {
        open(3, hide = true)

        library.addAll(0, listOf(50, 51, 52))
        completed += 3
        assertEquals(4, next(3))
    }

    @Test
    fun `a server page of new archives before an archive still listed does not offer it again`() = runTest {
        open(3, hide = true)

        library.addAll(0, listOf(50, 51, 52))
        assertEquals(4, next(3)) // 3 is not completed yet
    }

    @Test
    fun `new archives before a finished one whose windows do not meet do not send next backwards`() = runTest {
        // Row 1: the window at the remembered index starts at 1 and the one
        // before it at 0, so the two overlap instead of forming one run. The
        // row before the opened one is then only found from the index on.
        open(1, hide = true)

        library.addAll(0, listOf(50, 51, 52))
        completed += 1
        assertEquals(2, next(1))
    }

    // Tankoubon rows: counted in the index, never a reading target.

    @Test
    fun `tank rows are passed over for as many as three server pages`() = runTest {
        // Rows 3..10 are tanks: the window at the opened row ends in two of
        // them, two whole pages follow, and the third page starts with archive 3.
        library.addAll(3, (0 until 8).map { FIRST_TANK + it })
        open(2, hide = true)

        assertEquals(3, next(2))
    }

    @Test
    fun `a longer run of tank rows ends the list after three more server pages`() = runTest {
        // Rows 3..13 are tanks: three whole pages of them follow the window
        // at the opened row, and archive 3 only comes on the fourth.
        library.addAll(3, (0 until 11).map { FIRST_TANK + it })
        open(2, hide = true)

        assertEquals(NextArchiveResolver.NextResult.EndOfList, resolver.resolve(arcid(2)))
        assertEquals("the window at the opened row and three more", 4, server.requestCount)
    }

    @Test
    fun `a server page of tank rows after a finished archive is passed over`() = runTest {
        library.addAll(4, listOf(FIRST_TANK, FIRST_TANK + 1, FIRST_TANK + 2))
        open(3, hide = true)

        completed += 3
        assertEquals(4, next(3))
    }

    @Test
    fun `a tank row before the opened archive tells its slot`() = runTest {
        library.add(3, FIRST_TANK)
        open(3, hide = true)

        completed += 3
        assertEquals(4, next(3))
        completed += 4
        assertEquals(5, next(4))
    }

    @Test
    fun `finishing the first row offers the second`() = runTest {
        open(0, hide = true)

        completed += 0
        assertEquals(1, next(0))
        completed += 1
        assertEquals(2, next(1))
    }

    @Test
    fun `without a known row before, the remembered index tells the slot`() = runTest {
        open(5, hide = true, rowBeforeKnown = false)

        completed += 5
        assertEquals(6, next(5))
    }

    @Test
    fun `without a known row before, a server page of tank rows in the slot ends the list`() = runTest {
        library.addAll(4, listOf(FIRST_TANK, FIRST_TANK + 1, FIRST_TANK + 2))
        open(3, hide = true, rowBeforeKnown = false)

        completed += 3

        assertEquals(NextArchiveResolver.NextResult.EndOfList, resolver.resolve(arcid(3)))
    }

    @Test
    fun `finishing the only row of the hidden list ends it`() = runTest {
        completed += 1 until LIBRARY_SIZE
        open(0, hide = true)

        completed += 0

        assertEquals(NextArchiveResolver.NextResult.EndOfList, resolver.resolve(arcid(0)))
    }

    @Test
    fun `finishing the last row of the hidden list ends it`() = runTest {
        open(LIBRARY_SIZE - 1, hide = true)

        completed += LIBRARY_SIZE - 1

        assertEquals(
            NextArchiveResolver.NextResult.EndOfList,
            resolver.resolve(arcid(LIBRARY_SIZE - 1)),
        )
    }

    @Test
    fun `a list that shows completed archives offers them as next`() = runTest {
        completed += 4
        open(3, hide = false)

        assertEquals(4, next(3))
    }

    private companion object {
        const val LIBRARY_SIZE = 12
        const val SERVER_PAGE = 3
        const val FIRST_TANK = 1000
        const val PAGES = 10
    }
}
