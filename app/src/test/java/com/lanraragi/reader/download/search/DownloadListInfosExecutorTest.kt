package com.lanraragi.reader.download.search

import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.module.CoroutineModule
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The order and filter passes of the Downloads list, through
 * [DownloadListInfosExecutor.executeFilterAndSort] as the screen's view model
 * calls it (audit 2026-12-18 L-G8).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class DownloadListInfosExecutorTest {

    @get:Rule
    val appState = AppStateResetRule()

    private val sizes = mutableMapOf<String, Long>()

    @Before
    fun setUp() {
        ServiceRegistry.initializeForTest(CoroutineModule())
    }

    @Test
    fun tankUsesDistinctPhysicalMembersAndUnknownAlwaysSortsLast() = runBlocking {
        val rows = listOf(row("gone"), row("TANK_1"), row("normal", size = 5), row("empty"))
        val parts = mapOf("TANK_1" to listOf(row("a", size = 2), row("a", size = 2), row("b", size = 2)))
        sizes.remove("gone")
        val executor = DownloadListInfosExecutor(Dispatchers.Unconfined) {
            check(it.arcid != "TANK_1")
            sizes[it.arcid]
        }
        suspend fun sorted(id: Int) = executor.executeFilterAndSort(rows, id, parts).map { it.arcid }
        assertEquals(listOf("empty", "TANK_1", "normal", "gone"), sorted(R.id.sort_by_file_size_asc))
        assertEquals(listOf("normal", "TANK_1", "empty", "gone"), sorted(R.id.sort_by_file_size_desc))
        sizes.remove("b")
        assertEquals(listOf("empty", "normal", "gone", "TANK_1"), sorted(R.id.sort_by_file_size_asc))
    }

    /** A finished download whose directory size is already known, as after an earlier size sort. */
    private fun row(
        arcid: String,
        time: Long = 0L,
        rating: Float = 0f,
        title: String? = arcid,
        size: Long = 0L,
        tag: String = arcid,
    ) = DownloadInfo().apply {
        this.arcid = arcid
        this.time = time
        this.rating = rating
        this.title = title
        this.state = DownloadState.FINISH
        // Free field used as the row's name in the expectations below.
        this.label = tag
        sizes[arcid] = size
    }

    /** Runs menu item [id] over [rows] and returns the tags of the list handed to the screen. */
    private fun pass(id: Int, rows: List<DownloadInfo>): List<String?> {
        // Nothing measured yet in this pass: a size left by an earlier pass must not stand in.
        val executor = DownloadListInfosExecutor(Dispatchers.Unconfined) { sizes[it.arcid] }
        return runBlocking { executor.executeFilterAndSort(rows, id).map { it.label } }
    }

    private val library = listOf(
        row("e", time = 40, rating = 4.0f, title = "Bravo", size = 300),
        row("a", time = 10, rating = 1.0f, title = "echo", size = 600),
        row("g", time = 60, rating = 3.0f, title = "Alpha", size = 100),
        row("c", time = 30, rating = 5.0f, title = "golf", size = 700),
        row("f", time = 70, rating = 2.0f, title = "Delta", size = 200),
        row("b", time = 20, rating = 4.5f, title = "charlie", size = 500),
        row("d", time = 50, rating = 0.5f, title = "Foxtrot", size = 400),
    )

    @Test
    fun everyOrder_sortsByItsOwnKey_inBothDirections() {
        val ascending = mapOf(
            (R.id.sort_by_gallery_id_asc to R.id.sort_by_gallery_id_desc) to "abcdefg",
            (R.id.sort_by_create_time_asc to R.id.sort_by_create_time_desc) to "abcedgf",
            (R.id.sort_by_rating_asc to R.id.sort_by_rating_desc) to "dafgebc",
            // Case is ignored: a case-sensitive order would put "charlie" and "echo" after "Foxtrot".
            (R.id.sort_by_name_asc to R.id.sort_by_name_desc) to "gebfadc",
            (R.id.sort_by_file_size_asc to R.id.sort_by_file_size_desc) to "gfedbac",
        )
        for ((ids, expected) in ascending) {
            val (asc, desc) = ids
            assertEquals("ascending, expecting $expected", expected, pass(asc, library).joinToString(""))
            assertEquals("descending, expecting $expected reversed", expected.reversed(), pass(desc, library).joinToString(""))
        }
    }

    /**
     * Rows with the same key keep the order they had in the list, whichever
     * way the order runs: [key] gives the rows tagged t1..t3 one shared key
     * between those of "low" and "high".
     */
    private fun assertTiesKeepListOrder(asc: Int, desc: Int, key: (rank: Int, n: Int) -> DownloadInfo) {
        val rows = listOf(
            key(0, 0).apply { label = "low" },
            key(1, 1).apply { label = "t1" },
            key(2, 2).apply { label = "high" },
            key(1, 3).apply { label = "t2" },
            key(1, 4).apply { label = "t3" },
        )
        assertEquals(listOf("low", "t1", "t2", "t3", "high"), pass(asc, rows))
        assertEquals(listOf("high", "t1", "t2", "t3", "low"), pass(desc, rows))
    }

    @Test
    fun equalIds_keepTheirListOrder() =
        assertTiesKeepListOrder(R.id.sort_by_gallery_id_asc, R.id.sort_by_gallery_id_desc) { rank, _ ->
            row(listOf("a", "m", "z")[rank])
        }

    @Test
    fun equalTimes_keepTheirListOrder() =
        assertTiesKeepListOrder(R.id.sort_by_create_time_asc, R.id.sort_by_create_time_desc) { rank, n ->
            row("time$n", time = 100L * rank)
        }

    @Test
    fun equalRatings_keepTheirListOrder() =
        assertTiesKeepListOrder(R.id.sort_by_rating_asc, R.id.sort_by_rating_desc) { rank, n ->
            row("rating$n", rating = rank.toFloat())
        }

    @Test
    fun titlesEqualButForCase_keepTheirListOrder() =
        assertTiesKeepListOrder(R.id.sort_by_name_asc, R.id.sort_by_name_desc) { rank, n ->
            row("name$n", title = listOf("apple", listOf("", "Mango", "", "MANGO", "mango")[n], "zebra")[rank])
        }

    @Test
    fun equalSizes_keepTheirListOrder() =
        assertTiesKeepListOrder(R.id.sort_by_file_size_asc, R.id.sort_by_file_size_desc) { rank, n ->
            row("size$n", size = 1000L * rank)
        }

    @Test
    fun rowsWithoutATitle_comeLastInBothDirections_inListOrder() {
        val rows = listOf(
            row("n1", title = null),
            row("b", title = "b"),
            row("n2", title = null),
            row("A", title = "A"),
        )

        assertEquals(listOf("A", "b", "n1", "n2"), pass(R.id.sort_by_name_asc, rows))
        assertEquals(listOf("b", "A", "n1", "n2"), pass(R.id.sort_by_name_desc, rows))
    }

    @Test
    fun aStateFilter_keepsOnlyThatState_inListOrder() {
        val states = mapOf(
            R.id.download_done to DownloadState.FINISH,
            R.id.not_started to DownloadState.NONE,
            R.id.waiting to DownloadState.WAIT,
            R.id.downloading to DownloadState.DOWNLOAD,
            R.id.failed to DownloadState.FAILED,
        )
        // Two rows of every state, interleaved.
        val rows = (0 until 2).flatMap { round ->
            states.values.map { state -> row("${state.name}$round").apply { this.state = state } }
        }
        for ((id, state) in states) {
            assertEquals("filter for $state", listOf("${state.name}0", "${state.name}1"), pass(id, rows))
        }
    }

    @Test
    fun allAndDefault_handBackTheListUnchanged() {
        val expected = library.map { it.label }
        assertEquals(expected, pass(R.id.all, library))
        assertEquals(expected, pass(R.id.sort_by_default, library))
    }
}
