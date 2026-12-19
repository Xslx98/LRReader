package com.lanraragi.reader.dao

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Smoke tests for [ArchiveLocalStateDao] — the new unified per-archive
 * local state table introduced in L1.
 *
 * Validates that the @Entity is mappable by Room, that the IS NOT NULL
 * subsystem predicates filter rows correctly, and that the Flow query
 * emits on row changes. Migration coverage lives in
 * `MIGRATION_22_23_Test` (L1-2).
 */
@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [30],
    application = android.app.Application::class
)
// dao.insertNew() is @Deprecated for production (REPLACE wipes sibling columns)
// but is the right primitive for seeding fresh, distinct rows in these tests.
class ArchiveLocalStateDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: ArchiveLocalStateDao

    @Before
    fun setUp() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        dao = db.archiveLocalStateDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun row(
        arcid: String,
        serverProfileId: Long = 0L,
        archiveJson: String = """{"arcid":"$arcid"}""",
        downloadState: DownloadState? = null,
        downloadTime: Long? = null,
        downloadLabel: String? = null,
        historyTime: Long? = null,
        favoriteTime: Long? = null,
    ) = ArchiveLocalState(
        arcid = arcid,
        serverProfileId = serverProfileId,
        archiveJson = archiveJson,
        downloadState = downloadState,
        downloadTime = downloadTime,
        downloadLabel = downloadLabel,
        historyTime = historyTime,
        favoriteTime = favoriteTime,
    )

    @Test
    fun upsertAndLoad_roundTripsAllFields() = runTest {
        val state = ArchiveLocalState(
            arcid = "arc-1",
            serverProfileId = 7L,
            archiveJson = """{"arcid":"arc-1","title":"X"}""",
            downloadState = DownloadState.WAIT,
            downloadLegacy = 1,
            downloadTime = 1700000000000L,
            downloadLabel = "lab",
            downloadArchiveUri = "content://x",
            downloadRootUri = "content://root",
            downloadTankId = "TANK_1700000000",
            downloadFailureReason = DownloadFailureReason.NO_SPACE,
            historyTime = 1700000001000L,
            historyMode = 2,
            historyScrollFraction = 0.25f,
            historyScrollPage = 4,
            favoriteTime = 1700000002000L,
        )
        dao.insertNew(state)
        val loaded = dao.loadByArcidAndProfile("arc-1", 7L)
        assertNotNull(loaded)
        assertEquals(state, loaded)
    }

    @Test
    fun loadByArcid_missingReturnsNull() = runTest {
        assertNull(dao.loadByArcidAndProfile("nope", 0L))
    }

    @Test
    fun downloadList_filtersByDownloadStateNotNull() = runTest {
        dao.insertNew(row("d-only", downloadState = DownloadState.NONE, downloadTime = 1000L))
        dao.insertNew(row("h-only", historyTime = 2000L))
        dao.insertNew(row("f-only", favoriteTime = 3000L))
        dao.insertNew(row(
            "all-three",
            downloadState = DownloadState.FINISH,
            downloadTime = 4000L,
            historyTime = 4001L,
            favoriteTime = 4002L,
        ))

        val downloads = dao.getAllDownloads().map { it.arcid }
        assertEquals(listOf("all-three", "d-only"), downloads)
    }

    @Test
    fun historyList_filtersByHistoryTimeNotNull_orderDesc() = runTest {
        dao.insertNew(row("h-old", historyTime = 1000L))
        dao.insertNew(row("h-new", historyTime = 5000L))
        dao.insertNew(row("h-mid", historyTime = 3000L))
        dao.insertNew(row("not-h", downloadState = DownloadState.NONE, downloadTime = 9999L))

        val list = dao.getAllHistory().map { it.arcid }
        assertEquals(listOf("h-new", "h-mid", "h-old"), list)
    }

    @Test
    fun resetTransientDownloadStates_clearsWaitAndDownloadOnly() = runTest {
        dao.insertNew(row("waiting", downloadState = DownloadState.WAIT, downloadTime = 1L))
        dao.insertNew(row("active", downloadState = DownloadState.DOWNLOAD, downloadTime = 2L))
        dao.insertNew(row("done", downloadState = DownloadState.FINISH, downloadTime = 3L))
        dao.insertNew(row("failed", downloadState = DownloadState.FAILED, downloadTime = 4L))
        dao.insertNew(row("nonez", downloadState = DownloadState.NONE, downloadTime = 5L))
        dao.insertNew(row("history", historyTime = 6L)) // not a download

        val reset = dao.resetTransientDownloadStates()

        // The reset rows are reported so the interrupted queue can be offered back (A47).
        assertEquals(setOf("waiting", "active"), reset.toSet())
        assertEquals(DownloadState.NONE, dao.loadByArcidAndProfile("waiting", 0L)!!.downloadState)
        assertEquals(DownloadState.NONE, dao.loadByArcidAndProfile("active", 0L)!!.downloadState)
        assertEquals(DownloadState.FINISH, dao.loadByArcidAndProfile("done", 0L)!!.downloadState)
        assertEquals(DownloadState.FAILED, dao.loadByArcidAndProfile("failed", 0L)!!.downloadState)
        assertEquals(DownloadState.NONE, dao.loadByArcidAndProfile("nonez", 0L)!!.downloadState)
        // A history-only row has no download state; the reset must not give it one.
        assertNull(dao.loadByArcidAndProfile("history", 0L)!!.downloadState)
    }

    @Test
    fun resetTransientDownloadStates_reportsTheQueueOldestFirst() = runTest {
        // Inserted out of order: rowid order must not decide (A47).
        dao.insertNew(row("third", downloadState = DownloadState.WAIT, downloadTime = 30L))
        dao.insertNew(row("first", downloadState = DownloadState.DOWNLOAD, downloadTime = 10L))
        dao.insertNew(row("second", downloadState = DownloadState.WAIT, downloadTime = 20L))

        assertEquals(listOf("first", "second", "third"), dao.resetTransientDownloadStates())
    }

    @Test
    fun observeAllDownloads_emitsOnInsert() = runTest {
        // Initial empty state
        val initial = dao.observeAllDownloads().first()
        assertEquals(0, initial.size)

        dao.insertNew(row("d-1", downloadState = DownloadState.NONE, downloadTime = 1000L))

        val afterInsert = dao.observeAllDownloads().first()
        assertEquals(1, afterInsert.size)
        assertEquals("d-1", afterInsert[0].arcid)
    }

    // ── Composite-key per-profile write semantics (ADR-003) ──
    //
    // With PK (ARCID, SERVER_PROFILE_ID) each profile owns its own row.
    // A history/favorite write for a mirror copy read through another
    // profile creates/updates that profile's row and never touches a
    // different profile's download row — replacing the retired
    // `c72cc28d` CASE guard.

    @Test
    fun updateHistoryFields_isProfileScoped_leavesOtherProfileDownloadRowIntact() = runTest {
        dao.insertNew(row("mirror", serverProfileId = 7L, downloadState = DownloadState.FINISH, downloadTime = 1L))

        // Reading the mirror copy through profile 9 records history on its
        // OWN (mirror, 9) row; the profile-7 download row is untouched.
        dao.insertOrIgnoreHistory("mirror", 9L, """{"arcid":"mirror","v":2}""", 2000L, 0)
        dao.updateHistoryFields("mirror", 9L, """{"arcid":"mirror","v":2}""", 2000L, 0)

        val downloadRow = dao.loadByArcidAndProfile("mirror", 7L)!!
        assertEquals(7L, downloadRow.serverProfileId)
        assertEquals(DownloadState.FINISH, downloadRow.downloadState)
        assertNull(downloadRow.historyTime)

        val historyRow = dao.loadByArcidAndProfile("mirror", 9L)!!
        assertEquals(2000L, historyRow.historyTime)
        assertNull(historyRow.downloadState)
        assertEquals("""{"arcid":"mirror","v":2}""", historyRow.archiveJson)
    }

    @Test
    fun historyWrite_underDifferentProfile_createsSeparateRow() = runTest {
        dao.insertNew(row("h-row", serverProfileId = 7L, historyTime = 1000L))

        dao.insertOrIgnoreHistory("h-row", 9L, """{"arcid":"h-row"}""", 2000L, 0)
        dao.updateHistoryFields("h-row", 9L, """{"arcid":"h-row"}""", 2000L, 0)

        // The original (h-row, 7) row is untouched; (h-row, 9) is a new row.
        assertEquals(1000L, dao.loadByArcidAndProfile("h-row", 7L)!!.historyTime)
        assertEquals(2000L, dao.loadByArcidAndProfile("h-row", 9L)!!.historyTime)
        assertEquals(2, dao.getAllHistory().count { it.arcid == "h-row" })
    }

    @Test
    fun fillFavoriteIfAbsent_isProfileScoped_leavesOtherProfileDownloadRowIntact() = runTest {
        dao.insertNew(row("mirror-f", serverProfileId = 7L, downloadState = DownloadState.FINISH, downloadTime = 1L))

        dao.insertOrIgnoreFavorite("mirror-f", 9L, """{"arcid":"mirror-f"}""", 3000L)
        dao.fillFavoriteIfAbsent("mirror-f", 9L, 3000L)

        val downloadRow = dao.loadByArcidAndProfile("mirror-f", 7L)!!
        assertEquals(7L, downloadRow.serverProfileId)
        assertEquals(DownloadState.FINISH, downloadRow.downloadState)
        assertNull(downloadRow.favoriteTime)

        val favoriteRow = dao.loadByArcidAndProfile("mirror-f", 9L)!!
        assertEquals(3000L, favoriteRow.favoriteTime)
        assertNull(favoriteRow.downloadState)
    }

    // ── Composite-key additive method coverage (Task 2) ──

    @Test
    fun clearAndCollapse_areProfileScoped() = runTest {
        dao.insertOrIgnoreHistory("y", 1L, "{}", 10L, 0); dao.updateHistoryFields("y", 1L, "{}", 10L, 0)
        dao.insertOrIgnoreHistory("y", 2L, "{}", 20L, 0); dao.updateHistoryFields("y", 2L, "{}", 20L, 0)

        dao.clearHistorySubsystemForProfile("y", 1L)
        dao.deleteIfNoSubsystemForProfile("y", 1L)

        assertNull(dao.loadByArcidAndProfile("y", 1L))                       // (y,1) collapsed
        assertEquals(20L, dao.loadByArcidAndProfile("y", 2L)!!.historyTime)  // (y,2) intact
    }

    @Test
    fun favoriteCountForProfile_isPerProfile() = runTest {
        dao.insertOrIgnoreFavorite("f", 1L, "{}", 100L)
        dao.fillFavoriteIfAbsent("f", 1L, 100L)
        assertEquals(1, dao.favoriteCountForProfile("f", 1L))
        assertEquals(0, dao.favoriteCountForProfile("f", 2L))
    }

    @Test
    fun scrollFraction_isPerProfile() = runTest {
        dao.insertOrIgnoreHistory("z", 1L, "{}", 10L, 0); dao.updateHistoryFields("z", 1L, "{}", 10L, 0)
        dao.insertOrIgnoreHistory("z", 2L, "{}", 20L, 0); dao.updateHistoryFields("z", 2L, "{}", 20L, 0)

        dao.updateHistoryScrollForProfile("z", 1L, 6, 0.4f)

        assertEquals(SavedScroll(page = 6, fraction = 0.4f), dao.getHistoryScrollForProfile("z", 1L))
        assertEquals(SavedScroll(page = null, fraction = null), dao.getHistoryScrollForProfile("z", 2L))
        assertNull(dao.getHistoryScrollForProfile("none", 1L))
    }

    @Test
    fun clearingHistory_dropsTheScrollPage_withItsFraction() = runTest {
        // Every statement that clears or trims history: (name, clear).
        val clears: List<Pair<String, suspend () -> Unit>> = listOf(
            "one archive" to { dao.clearHistorySubsystemForProfile("z", 1L) },
            "all" to { dao.clearAllHistorySubsystems() },
            "a profile" to { dao.clearHistorySubsystemsForProfile(1L) },
            "trim a profile" to { dao.clearHistorySubsystemBeyondForProfile(1L, 0) },
        )
        for ((name, clear) in clears) {
            dao.insertOrIgnoreHistory("z", 1L, "{}", 10L, 0); dao.updateHistoryFields("z", 1L, "{}", 10L, 0)
            dao.updateHistoryScrollForProfile("z", 1L, 6, 0.4f)
            dao.insertOrIgnoreFavorite("z", 1L, "{}", 5L) // keeps the row once history is gone

            clear()

            assertEquals(name, SavedScroll(page = null, fraction = null), dao.getHistoryScrollForProfile("z", 1L))
        }
    }

    @Test
    fun loadDownloadRowByArcid_returnsDownloadRow_ignoringOtherProfileRows() = runTest {
        dao.insertNew(row("d", serverProfileId = 5L, downloadState = DownloadState.FINISH, downloadTime = 1L))
        dao.insertOrIgnoreHistory("d", 6L, "{}", 2L, 0)
        dao.updateHistoryFields("d", 6L, "{}", 2L, 0)

        val dl = dao.loadDownloadRowByArcid("d")!!
        assertEquals(5L, dl.serverProfileId)
        assertEquals(DownloadState.FINISH, dl.downloadState)
    }

    @Test
    fun getDownloadProfileIdByArcid_matchesDownloadRow_ignoresOthers() = runTest {
        dao.insertNew(row("pid", serverProfileId = 5L, downloadState = DownloadState.FINISH, downloadTime = 1L))
        dao.insertOrIgnoreHistory("pid", 6L, "{}", 2L, 0)
        dao.updateHistoryFields("pid", 6L, "{}", 2L, 0)

        assertEquals(5L, dao.getDownloadProfileIdByArcid("pid"))
        assertNull(dao.getDownloadProfileIdByArcid("absent"))
    }

    @Test
    fun updateArchiveJson_profileVsDownload_targetTheRightRow() = runTest {
        dao.insertNew(row("j", serverProfileId = 5L, downloadState = DownloadState.FINISH, downloadTime = 1L))
        dao.insertOrIgnoreHistory("j", 6L, """{"arcid":"j","v":0}""", 2L, 0)
        dao.updateHistoryFields("j", 6L, """{"arcid":"j","v":0}""", 2L, 0)

        dao.updateArchiveJsonForProfile("j", 6L, """{"arcid":"j","v":"hist"}""")
        dao.updateArchiveJsonForDownload("j", """{"arcid":"j","v":"dl"}""")

        assertEquals("""{"arcid":"j","v":"dl"}""", dao.loadByArcidAndProfile("j", 5L)!!.archiveJson)
        assertEquals("""{"arcid":"j","v":"hist"}""", dao.loadByArcidAndProfile("j", 6L)!!.archiveJson)
    }

    // ── Batch wrappers (single-transaction bulk writes) ──

    @Test
    fun upsertDownloadBatchMerged_writesAllRows_preservesSiblingColumns() = runTest {
        // Pre-existing history-bearing row: the batch download upsert must
        // keep its history columns (same contract as the per-row upsert),
        // and the row builder must see each row's stored state to merge on.
        dao.insertNew(row("b-hist", serverProfileId = 1L, historyTime = 777L))
        val sawStoredRow = mutableMapOf<String, Boolean>()

        dao.upsertDownloadBatchMerged(
            listOf("b-hist", "b-new1", "b-new2").map { id ->
                DownloadInfo().apply { arcid = id; serverProfileId = 1L }
            }
        ) { info, existing ->
            sawStoredRow[info.arcid] = existing != null
            DownloadUpsertRow(
                arcid = info.arcid,
                serverProfileId = 1L,
                archiveJson = """{"arcid":"${info.arcid}"}""",
                downloadState = DownloadState.WAIT,
                downloadLegacy = 0,
                downloadTime = 1000L,
                downloadLabel = null,
                downloadArchiveUri = null,
                downloadRootUri = null,
                downloadFailureReason = null,
            )
        }

        assertEquals(3, dao.getAllDownloads().size)
        val histRow = dao.loadByArcidAndProfile("b-hist", 1L)!!
        assertEquals(777L, histRow.historyTime)
        assertEquals(DownloadState.WAIT, histRow.downloadState)
        assertEquals(mapOf("b-hist" to true, "b-new1" to false, "b-new2" to false), sawStoredRow)
    }

    @Test
    fun upsertHistoryBatch_writesAllRows() = runTest {
        dao.upsertHistoryBatch(
            (1..3).map { i ->
                HistoryUpsertRow(
                    arcid = "hb-$i",
                    serverProfileId = 1L,
                    archiveJson = """{"arcid":"hb-$i"}""",
                    historyTime = 1000L * i,
                    historyMode = 0,
                )
            }
        ) { _, incoming -> incoming }

        assertEquals(listOf("hb-3", "hb-2", "hb-1"), dao.getHistoryByServer(1L).map { it.arcid })
    }

    @Test
    fun clearDownloadAndPruneBatch_clearsPresent_skipsAbsent_preservesHistoryRows() = runTest {
        dao.insertNew(row("c-dl", serverProfileId = 1L, downloadState = DownloadState.FINISH, downloadTime = 1L))
        dao.insertNew(row(
            "c-mixed",
            serverProfileId = 1L,
            downloadState = DownloadState.FINISH,
            downloadTime = 2L,
            historyTime = 999L,
        ))

        dao.clearDownloadAndPruneBatch(listOf("c-dl", "c-mixed", "c-absent"))

        // Download-only row collapsed; mixed row keeps its history subsystem.
        assertNull(dao.loadByArcidAndProfile("c-dl", 1L))
        val mixed = dao.loadByArcidAndProfile("c-mixed", 1L)!!
        assertNull(mixed.downloadState)
        assertEquals(999L, mixed.historyTime)
        assertEquals(0, dao.getAllDownloads().size)
    }

    // ── History trim (count-gated fast path) ──
    //
    // trimHistoryForProfile runs on EVERY archive open (putHistoryInfo),
    // so the common already-bounded case must not pay for the NOT-IN
    // subquery + empty-row scan. These characterization tests lock the
    // gate's boundary semantics: strictly-over trims, at-limit is a no-op.

    @Test
    fun trimHistoryForProfile_overLimit_clearsOldestAndCollapsesEmptyRows() = runTest {
        dao.insertNew(row("t-old", serverProfileId = 1L, historyTime = 1000L))
        dao.insertNew(row("t-mid", serverProfileId = 1L, historyTime = 2000L))
        dao.insertNew(row("t-new", serverProfileId = 1L, historyTime = 3000L))
        // Oldest row also has a download subsystem — trim must clear its
        // history columns but keep the row alive.
        dao.insertNew(row(
            "t-dl",
            serverProfileId = 1L,
            historyTime = 500L,
            downloadState = DownloadState.FINISH,
            downloadTime = 1L,
        ))

        dao.trimHistoryForProfile(1L, 2)

        assertEquals(
            listOf("t-new", "t-mid"),
            dao.getHistoryByServer(1L).map { it.arcid }
        )
        // History-only trimmed row collapsed entirely…
        assertNull(dao.loadByArcidAndProfile("t-old", 1L))
        // …download-bearing trimmed row survives without history columns.
        val dlRow = dao.loadByArcidAndProfile("t-dl", 1L)!!
        assertNull(dlRow.historyTime)
        assertEquals(DownloadState.FINISH, dlRow.downloadState)
    }

    @Test
    fun trimHistoryForProfile_atLimit_keepsEverything() = runTest {
        dao.insertNew(row("a1", serverProfileId = 1L, historyTime = 1000L))
        dao.insertNew(row("a2", serverProfileId = 1L, historyTime = 2000L))

        dao.trimHistoryForProfile(1L, 2)

        assertEquals(2, dao.getHistoryByServer(1L).size)
    }

    @Test
    fun trimHistoryForProfile_onlyCountsTargetProfile() = runTest {
        // Profile 1 is under its limit; profile 2's rows must neither be
        // counted against profile 1 nor trimmed by profile 1's pass.
        dao.insertNew(row("p1-a", serverProfileId = 1L, historyTime = 1000L))
        dao.insertNew(row("p2-a", serverProfileId = 2L, historyTime = 100L))
        dao.insertNew(row("p2-b", serverProfileId = 2L, historyTime = 200L))
        dao.insertNew(row("p2-c", serverProfileId = 2L, historyTime = 300L))

        dao.trimHistoryForProfile(1L, 2)

        assertEquals(1, dao.getHistoryByServer(1L).size)
        assertEquals(3, dao.getHistoryByServer(2L).size)
    }
}
