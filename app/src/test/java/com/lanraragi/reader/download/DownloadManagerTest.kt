package com.lanraragi.reader.download

import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.awaitUntil
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.dao.DownloadInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import kotlinx.coroutines.flow.first
import com.lanraragi.reader.settings.DownloadSettings
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import com.lanraragi.reader.dao.DownloadState

/**
 * Unit tests for [DownloadManager] — the core download state management class.
 *
 * Uses Robolectric for Android Context + an in-memory Room database served
 * through a test DataModule.
 */

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class DownloadManagerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var env: SteeredWorkerEnv
    private lateinit var fixture: DownloadEngineFixture

    private val manager get() = fixture.manager
    private var concurrentDownloadsBefore = 0
    private val db get() = fixture.db
    private val testScope get() = fixture.scope

    /**
     * Strong references for listeners registered via [listen].
     * [DownloadEventBus] holds listeners weakly, so an anonymous listener
     * nothing else references can be collected by any GC before the event
     * fires, and the test then waits for a callback that can never arrive.
     */
    private val heldListeners = mutableListOf<DownloadInfoListener>()

    private fun listen(listener: DownloadInfoListener) {
        heldListeners += listener
        manager.addDownloadInfoListener(listener)
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        // KeyStore is unavailable under Robolectric: plain prefs stand in.
        SecureCredentialStore.initialize(context)
        SecureCredentialStore.initializeForTesting(context.getSharedPreferences("lrr_auth_test", Context.MODE_PRIVATE))
        // The real manager on an in-memory Room database. Its workers are
        // real too, but held before their first request (env never serves),
        // so a started download stays DOWNLOAD and the ones behind it WAIT.
        env = SteeredWorkerEnv(tmp.root)
        fixture = DownloadEngineFixture(context, env, com.lanraragi.reader.reading.ReadingDownloadHooks(context))
        installActiveServer("http://localhost:3000")
        concurrentDownloadsBefore = DownloadSettings.getConcurrentDownloads()
    }

    @After
    fun tearDown() {
        fixture.close()
        SecureCredentialStore.clear()
        DownloadSettings.setDownloadOrder(true)
        DownloadSettings.setConcurrentDownloads(concurrentDownloadsBefore)
    }

    private fun storedRows() = runBlocking { fixture.dbRepo.getAllDownloadInfo() }

    // ═══════════════════════════════════════════════════════════
    // A. Construction & Data Loading
    // ═══════════════════════════════════════════════════════════

    @Test
    fun constructor_loadsEmptyListFromEmptyDb() {
        // Manager was created in setUp with an empty DB
        assertTrue(manager.allDownloadInfoList.isEmpty())
        assertEquals(0, manager.downloadInfoList.size)
    }

    @Test
    fun constructor_loadsExistingDownloads() {
        // Insert downloads into DB before constructing a new manager
        val info1 = DownloadInfo().apply {
            arcid = "token1"
            title = "Gallery One"
            state = DownloadState.NONE
            time = System.currentTimeMillis()
        }
        val info2 = DownloadInfo().apply {
            arcid = "token2"
            title = "Gallery Two"
            state = DownloadState.FINISH
            time = System.currentTimeMillis() + 1
        }
        runBlocking {
            ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfo(info1)
            ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfo(info2)
        }

        fixture.restart()
        val freshManager = manager

        assertEquals(2, freshManager.allDownloadInfoList.size)
        assertTrue(freshManager.containDownloadInfo("token1"))
        assertTrue(freshManager.containDownloadInfo("token2"))
    }

    @Test
    fun constructor_loadsExistingLabels() {
        // Insert labels into DB before constructing a new manager
        runBlocking {
            ServiceRegistry.dataModule.downloadDbRepository.addDownloadLabel("Comics")
            ServiceRegistry.dataModule.downloadDbRepository.addDownloadLabel("Manga")
        }

        fixture.restart()
        val freshManager = manager

        val labels = freshManager.labelList.map { it.label }
        assertTrue("Comics" in labels)
        assertTrue("Manga" in labels)
    }

    // ═══════════════════════════════════════════════════════════
    // B. Download Lifecycle
    // ═══════════════════════════════════════════════════════════

    @Test
    fun startDownload_addsInfoToListAndPersistsIt() {
        val gallery = DownloadInfo().apply {
            arcid = "tok_2001"
            title = "Test Download"
        }
        // Start download with null (default) label
        manager.startDownload(gallery.toArchive(), null)

        assertEquals(listOf("tok_2001"), env.built)
        assertEquals("the only download runs at once", DownloadState.DOWNLOAD, manager.getDownloadState("tok_2001"))
        assertEquals(listOf("tok_2001"), manager.activeArcids)
        // The screens see it through Room.
        awaitUntil(message = "the started download never reached Room") {
            runBlocking { db.archiveLocalStateDao().getAllDownloads() }.any { it.arcid == "tok_2001" }
        }
    }

    /**
     * Audit 2026-10-04 C03 (user ruling): starting a download is not reading.
     * It used to write a history row and trim history to 100 per profile, so a
     * bulk download evicted the user's real reading history.
     */
    @Test
    fun startDownload_doesNotWriteReadingHistory() {
        val gallery = DownloadInfo().apply {
            arcid = "tok_2010"
            title = "Downloaded, not read"
        }

        manager.startDownload(gallery.toArchive(), null)

        val dao = db.archiveLocalStateDao()
        awaitUntil(message = "download row was never persisted") {
            runBlocking { dao.getAllDownloads() }.any { it.arcid == "tok_2010" }
        }
        assertTrue(runBlocking { dao.getAllHistory() }.none { it.arcid == "tok_2010" })
    }

    /**
     * Audit 2026-10-04 C17 (SCAL-04): "download selected" persists the whole
     * selection in one batch instead of one write per archive.
     */
    @Test
    fun startDownloads_queuesAllInOneBatchWrite() {
        fixture.seedRows(downloadRow("tok_2100"))
        val existing = manager.getDownloadInfo("tok_2100")!!
        val fresh = (1..5).map { i -> DownloadInfo().apply { arcid = "tok_21$i"; title = "New $i" } }

        manager.startDownloads(fresh.map { it.toArchive() } + existing.toArchive(), null)

        // One at a time by default: the first of the selection runs, the rest queue behind it in order.
        assertEquals(listOf("tok_211"), env.built)
        assertEquals(DownloadState.DOWNLOAD, manager.getDownloadState("tok_211"))
        for (arcid in (2..5).map { "tok_21$it" } + "tok_2100") {
            assertEquals(arcid, DownloadState.WAIT, manager.getDownloadState(arcid))
        }
        val dao = db.archiveLocalStateDao()
        awaitUntil(message = "batch rows were never persisted") {
            runBlocking { dao.getAllDownloads() }.count { it.arcid.startsWith("tok_21") } == 6
        }
    }

    // The list orders by DOWNLOAD_TIME alone and a drag rotates those times:
    // rows staged in one millisecond must not share one, or no drag reorders them.
    @Test
    fun startDownloads_givesEachNewRowItsOwnLaterTime() {
        val fresh = (1..20).map { i -> DownloadInfo().apply { arcid = "tok_23$i"; title = "Batch $i" } }

        manager.startDownloads(fresh.map { it.toArchive() }, null)

        val times = fresh.map { info -> manager.downloadInfoList.first { it.arcid == info.arcid }.time }
        assertEquals("distinct times", times.size, times.toSet().size)
        assertEquals("each staged after the one before", times.sorted(), times)
    }

    @Test
    fun startDownload_existingDownload_restartsIt() {
        fixture.seedRows(downloadRow("tok_2002", DownloadState.FAILED))
        val failed = manager.getDownloadInfo("tok_2002")!!

        manager.startDownload(failed.toArchive(), null)

        assertEquals(DownloadState.DOWNLOAD, manager.getDownloadState("tok_2002"))
        assertEquals("one row, started again", 1, manager.allDownloadInfoList.size)
        assertEquals(listOf("tok_2002"), env.built)
        runBlocking { manager.repo.awaitDbWrites() }
        assertEquals(DownloadState.DOWNLOAD, runBlocking { fixture.dbRepo.observeDownloadStates().first() }["tok_2002"])
    }

    @Test
    fun deleteDownload_removesFromAllLists() {
        fixture.seedRows(downloadRow("tok_2003", DownloadState.FINISH), downloadRow("tok_keep", DownloadState.FINISH))
        assertEquals(setOf("tok_2003", "tok_keep"), storedRows().map { it.arcid }.toSet())

        manager.deleteDownload("tok_2003")

        assertFalse(manager.containDownloadInfo("tok_2003"))
        assertNull(manager.getDownloadInfo("tok_2003"))
        assertEquals(listOf("tok_keep"), manager.allDownloadInfoList.map { it.arcid })
        assertEquals(listOf("tok_keep"), manager.defaultDownloadInfoList.map { it.arcid })
        // The row is gone from Room too, or the next start would bring it back.
        runBlocking { manager.repo.awaitDbWrites() }
        assertEquals(listOf("tok_keep"), storedRows().map { it.arcid })
    }

    @Test
    fun stopAllDownload_stopsAllActive() {
        fixture.seedRows(downloadRow("tok_idle", DownloadState.FINISH))
        fixture.start("tok_1", "tok_2", "tok_3")
        assertEquals(
            listOf(DownloadState.DOWNLOAD, DownloadState.WAIT, DownloadState.WAIT),
            (1..3).map { manager.getDownloadState("tok_$it") },
        )

        manager.stopAllDownload()

        for (i in 1..3) assertEquals("tok_$i", DownloadState.NONE, manager.getDownloadState("tok_$i"))
        assertEquals("a finished download is not the stop's to change", DownloadState.FINISH, manager.getDownloadState("tok_idle"))
        assertTrue(manager.isIdle)
        assertEquals("nothing queued was started by the stop", listOf("tok_1"), env.built)
    }

    @Test
    fun getDownloadState_returnsCorrectState() {
        // Non-existent returns INVALID
        assertEquals(DownloadState.INVALID, manager.getDownloadState("nonexistent"))

        // Added returns the correct state
        val gallery = DownloadInfo().apply {
            arcid = "tok_2005"
            title = "State Test"
        }
        manager.addDownload(gallery.toArchive(), null, DownloadState.FINISH)
        assertEquals(DownloadState.FINISH, manager.getDownloadState("tok_2005"))
    }

    // ═══════════════════════════════════════════════════════════
    // C. Label Management
    // ═══════════════════════════════════════════════════════════

    @Test
    fun addLabel_createsNewLabelInDbAndList() {
        manager.addLabel("NewLabel")

        val labels = manager.labelList.map { it.label }
        assertTrue("NewLabel" in labels)

        // Verify in DB (the write is launched on the injected scope)
        awaitUntil(message = "NewLabel never reached the DB") {
            runBlocking { ServiceRegistry.dataModule.downloadDbRepository.getAllDownloadLabels() }
                .any { it.label == "NewLabel" }
        }
    }

    @Test
    fun renameLabel_updatesInfoLabels() {
        manager.addLabel("OldName")

        // Add a download with that label
        val gallery = DownloadInfo().apply {
            arcid = "tok_4001"
            title = "Labeled"
        }
        manager.addDownload(gallery.toArchive(), "OldName", DownloadState.NONE)

        // Rename the label
        manager.renameLabel("OldName", "NewName")

        // Verify label list updated
        val labels = manager.labelList.map { it.label }
        assertFalse("OldName" in labels)
        assertTrue("NewName" in labels)

        // Verify the download's label was updated
        val info = manager.getDownloadInfo("tok_4001")
        assertEquals("NewName", info?.label)
    }

    @Test
    fun removeLabel_movesInfoToDefault() {
        manager.addLabel("ToRemove")

        // Add a download with that label
        val gallery = DownloadInfo().apply {
            arcid = "tok_4002"
            title = "Will Move"
        }
        manager.addDownload(gallery.toArchive(), "ToRemove", DownloadState.NONE)

        // Delete the label
        manager.deleteLabel("ToRemove")

        // Verify label removed
        val labels = manager.labelList.map { it.label }
        assertFalse("ToRemove" in labels)

        // Verify the download moved to default (null label)
        val info = manager.getDownloadInfo("tok_4002")
        assertNull("Download should have null label (default)", info?.label)

        // Verify it's in the default list
        assertTrue(manager.defaultDownloadInfoList.any { it.arcid == "tok_4002" })
    }

    @Test
    fun getLabelList_returnsAllLabels() {
        manager.addLabel("Alpha")
        manager.addLabel("Beta")
        manager.addLabel("Gamma")

        val labels = manager.labelList.map { it.label }
        assertEquals(3, labels.size)
        assertTrue("Alpha" in labels)
        assertTrue("Beta" in labels)
        assertTrue("Gamma" in labels)
    }

    // ═══════════════════════════════════════════════════════════
    // D. Listener Notifications
    // ═══════════════════════════════════════════════════════════

    @Test
    fun addDownloadInfoListener_receivesCallbacks() {
        val events = mutableListOf<String>()
        val listener = object : FakeDownloadInfoListener() {
            override fun onRenameLabel(from: String, to: String) {
                events.add("rename:$from>$to")
            }
            override fun onUpdateLabels() {
                events.add("updateLabels")
            }
        }
        listen(listener)

        manager.addLabel("ListenerLabel")
        manager.renameLabel("ListenerLabel", "Renamed")

        assertTrue("updateLabels" in events)
        assertTrue("rename:ListenerLabel>Renamed" in events)
    }

    @Test
    fun removeDownloadInfoListener_stopsReceiving() {
        val events = mutableListOf<String>()
        val listener = object : FakeDownloadInfoListener() {
            override fun onUpdateLabels() {
                events.add("updateLabels")
            }
        }
        manager.addDownloadInfoListener(listener)

        manager.addLabel("First")
        assertEquals(1, events.size)

        manager.removeDownloadInfoListener(listener)

        manager.addLabel("Second")
        assertEquals(1, events.size) // Still 1 — listener was removed
    }

    // ═══════════════════════════════════════════════════════════
    // E. Query Methods
    // ═══════════════════════════════════════════════════════════

    @Test
    fun containDownloadInfo_returnsTrueForExisting() {
        assertFalse(manager.containDownloadInfo("tok_6001"))

        val gallery = DownloadInfo().apply {
            arcid = "tok_6001"
            title = "Contain Test"
        }
        manager.addDownload(gallery.toArchive(), null, DownloadState.NONE)

        assertTrue(manager.containDownloadInfo("tok_6001"))
    }

    @Test
    fun getDownloadInfo_returnsCorrectInfo() {
        assertNull(manager.getDownloadInfo("tok_6002"))

        val gallery = DownloadInfo().apply {
            arcid = "tok_6002"
            title = "Info Test"
        }
        manager.addDownload(gallery.toArchive(), null, DownloadState.NONE)

        val info = manager.getDownloadInfo("tok_6002")
        assertNotNull(info)
        assertEquals("tok_6002", info!!.arcid)
        assertEquals("Info Test", info.title)
    }

    @Test
    fun getDownloadCount_returnsCorrectCount() {
        assertEquals(0, manager.allDownloadInfoList.size)

        for (i in 1..5) {
            val gallery = DownloadInfo().apply {
                arcid = "tok_$i"
                title = "Count $i"
            }
            manager.addDownload(gallery.toArchive(), null, DownloadState.NONE)
        }

        assertEquals(5, manager.allDownloadInfoList.size)
        assertEquals(5, manager.downloadInfoList.size)
    }

    // ═══════════════════════════════════════════════════════════
    // Helper: Fake DownloadInfoListener with no-op defaults
    // ═══════════════════════════════════════════════════════════

    // ===============================================================
    // F. Thread Safety -- assertMainThread coverage
    // ===============================================================

    @Test
    fun publicMethods_throwOnBackgroundThread() {
        val methodsToCheck: List<Pair<String, () -> Unit>> = listOf(
            "containLabel" to { manager.containLabel("x") },
            "containDownloadInfo" to { manager.containDownloadInfo("") },
            "labelList" to { manager.labelList },
            "getLabelCount" to { manager.getLabelCount(null) },
            "allDownloadInfoList" to { manager.allDownloadInfoList },
            "defaultDownloadInfoList" to { manager.defaultDownloadInfoList },
            "getLabelDownloadInfoList" to { manager.getLabelDownloadInfoList(null) },
            "downloadInfoList" to { manager.downloadInfoList },
            "getDownloadInfo" to { manager.getDownloadInfo("") },
            "getDownloadState" to { manager.getDownloadState("") },
            "addDownloadInfoListener" to { manager.addDownloadInfoListener(FakeDownloadInfoListener()) },
            "removeDownloadInfoListener" to { manager.removeDownloadInfoListener(FakeDownloadInfoListener()) },
            "setDownloadListener" to { manager.setDownloadListener(null) },
            "isIdle" to { manager.isIdle },
            "resetAllReadingProgress" to { manager.resetAllReadingProgress() },
            // The mutators. Each is called with nothing to do, so only its own
            // guard can throw: a deeper layer's guard is not reached.
            "startDownloads" to { manager.startDownloads(emptyList(), null) },
            "startRangeDownload" to { manager.startRangeDownload(emptyList()) },
            "stopRangeDownload" to { manager.stopRangeDownload(emptyList()) },
            "deleteRangeDownloadAndFiles" to { manager.deleteRangeDownloadAndFiles(emptyList(), emptyList(), deleteFiles = false) },
            "moveDownloadOrder" to { manager.moveDownloadOrder(emptyList(), 0, 0) },
            "purgeImportedArchiveRows" to { manager.purgeImportedArchiveRows() },
            "changeLabel" to { manager.changeLabel(emptyList(), null) },
            // These reach a guarded layer below whatever they are given.
            "startDownload" to { manager.startDownload(downloadRow("bg_1").toArchive(), null) },
            "startAllDownload" to { manager.startAllDownload() },
            "addDownload" to { manager.addDownload(downloadRow("bg_2").toArchive(), null) },
            "stopDownload" to { manager.stopDownload("bg_1") },
            "stopCurrentDownload" to { manager.stopCurrentDownload() },
            "stopAllDownload" to { manager.stopAllDownload() },
            "pauseAllForSystemBudget" to { manager.pauseAllForSystemBudget() },
            "deleteDownload" to { manager.deleteDownload("bg_1") },
            "deleteDownloadAndFiles" to { manager.deleteDownloadAndFiles("bg_1", deleteFiles = false) },
            "deleteRangeDownload" to { manager.deleteRangeDownload(emptyList()) },
            "updateDownloadInfo" to { manager.updateDownloadInfo("bg_1") { } },
            "addLabel" to { manager.addLabel("bg") },
            "moveLabel" to { manager.moveLabel(0, 0) },
            "renameLabel" to { manager.renameLabel("a", "b") },
            "deleteLabel" to { manager.deleteLabel("a") },
        )

        for ((name, block) in methodsToCheck) {
            var thrown: Throwable? = null
            val t = Thread {
                try {
                    block()
                } catch (e: Throwable) {
                    thrown = e
                }
            }
            t.start()
            t.join(5000)
            assertTrue(
                "$name should throw IllegalStateException on background thread, but threw: $thrown",
                thrown is IllegalStateException
            )
        }
        assertTrue("no call got through to change anything", manager.allDownloadInfoList.isEmpty())
        assertTrue(manager.labelList.isEmpty())
        assertTrue(env.built.isEmpty())
    }

    @Test
    fun awaitInitAsync_throwsOnMainThread() {
        // Use a real IO dispatcher so init is not already complete by the time
        // we try to await it from the main thread.
        val lazyScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val uninitManager = DownloadManager(context, lazyScope)
        try {
            assertThrows(IllegalStateException::class.java) {
                // Robolectric runs tests on the main looper, so launching a
                // runBlocking here executes awaitInitAsync on the main thread
                // and the guard inside the suspend function must fire.
                kotlinx.coroutines.runBlocking {
                    uninitManager.awaitInitAsync()
                }
            }
        } finally {
            lazyScope.cancel()
        }
    }

    /**
     * Race regression test for W0-1.
     *
     * The pre-fix [DownloadManager.loadDataFromDb] wrote directly into the
     * main-thread-only collections (mLabelList, mLabelSet, mMap, ...) from the
     * IO coroutine. With a real [Dispatchers.IO] scope this races with any
     * main-thread reader (such as `containLabel`), and would intermittently
     * surface as `ConcurrentModificationException`, partial-state reads, or
     * `HashMap` data corruption.
     *
     * Each iteration constructs a fresh manager backed by a real IO dispatcher,
     * spams the public read API while the IO phase is in flight, drains the
     * main looper to let the new publish phase post run, then waits for init
     * and asserts the published state is complete.
     *
     * The fix guarantees that the IO phase only touches the database; all
     * shared-collection writes happen via [DownloadManager.runOnMainThread] on
     * the test main thread. With the fix this test runs 1000 iterations
     * without throwing.
     */
    @Test
    fun loadDataFromDb_concurrentReads_isStable_underBackgroundIo() {
        // Pre-populate the DB once.
        val labelCount = 50
        val infoCount = 200
        val labelStrings = (0 until labelCount).map { "race-label-$it" }
        runBlocking {
            for (s in labelStrings) {
                ServiceRegistry.dataModule.downloadDbRepository.addDownloadLabel(s)
            }
            for (i in 0 until infoCount) {
                val info = DownloadInfo().apply {
                    arcid = "race-token-$i"
                    title = "race title $i"
                    label = labelStrings[i % labelCount]
                    state = DownloadState.NONE
                    time = System.currentTimeMillis() + i
                }
                ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfo(info)
            }
        }

        val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            repeat(1000) { iteration ->
                val freshManager = DownloadManager(context, ioScope)

                // Spam main-thread reads while the IO phase is in flight on the
                // background dispatcher. None of these should throw and none
                // should observe a partially-mutated collection.
                for (spin in 0 until 50) {
                    try {
                        // Snapshot copies — exercises iteration of the live list.
                        val labelsSnapshot = freshManager.labelList.toList()
                        // Existence checks — exercises HashSet read concurrent
                        // with what used to be a HashSet write.
                        freshManager.containLabel(labelStrings[spin % labelCount])
                        freshManager.containDownloadInfo("race-token-$spin")
                        // Sanity assertion: snapshot must never be partially
                        // populated. It is either empty (publish hasn't run) or
                        // exactly the full label set.
                        val size = labelsSnapshot.size
                        assertTrue(
                            "iter=$iteration spin=$spin: unexpected partial labelList size $size",
                            size == 0 || size == labelCount
                        )
                    } catch (e: ConcurrentModificationException) {
                        fail("iter=$iteration spin=$spin: ConcurrentModificationException $e")
                    }
                    if (spin % 5 == 0) {
                        org.robolectric.shadows.ShadowLooper.idleMainLooper()
                    }
                }

                // Drain the publish post and confirm init completed cleanly.
                // We cannot use runBlocking { awaitInitAsync() } here because
                // it would block the main thread, preventing the main looper
                // from processing the mainHandler.post dispatched by the IO
                // coroutine — a deadlock. Instead, poll: drain the looper then
                // sleep briefly until the publish phase has landed.
                awaitUntil(timeoutMs = 5_000, message = "iter=$iteration: init did not complete within timeout") {
                    freshManager.labelList.size == labelCount
                }
                assertEquals(
                    "iter=$iteration: published label count mismatch",
                    labelCount,
                    freshManager.labelList.size
                )
                assertEquals(
                    "iter=$iteration: published info count mismatch",
                    infoCount,
                    freshManager.allDownloadInfoList.size
                )
            }
        } finally {
            ioScope.cancel()
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
        }
    }

    // ═══════════════════════════════════════════════════════════
    // G. Sort Order Invariants (binary-insertion correctness)
    // ═══════════════════════════════════════════════════════════

    @Test
    fun loadedDownloads_areListedNewestFirst_overallAndPerLabel() {
        manager.addLabel("SortLabel")
        // Timestamps deliberately out of order; odd ones carry the label.
        val timestamps = listOf(500L, 100L, 900L, 300L, 700L)
        fixture.seedRows(
            *timestamps.mapIndexed { i, ts ->
                downloadRow("tok_sort_$i", time = ts, label = "SortLabel".takeIf { i % 2 == 1 })
            }.toTypedArray()
        )

        assertEquals(
            listOf("tok_sort_2", "tok_sort_4", "tok_sort_0", "tok_sort_3", "tok_sort_1"),
            manager.allDownloadInfoList.map { it.arcid },
        )
        assertEquals(
            listOf("tok_sort_3", "tok_sort_1"),
            manager.getLabelDownloadInfoList("SortLabel")!!.map { it.arcid },
        )
        assertEquals(
            listOf("tok_sort_2", "tok_sort_4", "tok_sort_0"),
            manager.defaultDownloadInfoList.map { it.arcid },
        )
    }

    @Test
    fun changeLabel_maintainsSortOrder() {
        manager.addLabel("SourceLabel")
        manager.addLabel("DestLabel")

        // Two rows in DestLabel, and one in SourceLabel whose time falls between them.
        fixture.seedRows(
            downloadRow("tok_dest_0", time = 900L, label = "DestLabel"),
            downloadRow("tok_dest_1", time = 300L, label = "DestLabel"),
            downloadRow("tok_src", time = 600L, label = "SourceLabel"),
        )

        // Move the source item to DestLabel
        manager.changeLabel(listOf(manager.getDownloadInfo("tok_src")!!), "DestLabel")

        assertEquals(
            listOf("tok_dest_0", "tok_src", "tok_dest_1"),
            manager.getLabelDownloadInfoList("DestLabel")!!.map { it.arcid },
        )
        assertTrue(manager.getLabelDownloadInfoList("SourceLabel")!!.isEmpty())
    }

    @Test
    fun deleteLabel_maintainsSortOrderInDefaultList() {
        manager.addLabel("ToDelete")

        fixture.seedRows(
            downloadRow("tok_def", time = 500L),
            downloadRow("tok_del_0", time = 800L, label = "ToDelete"),
            downloadRow("tok_del_1", time = 200L, label = "ToDelete"),
        )

        // Delete the label: its rows merge into the default list by time.
        manager.deleteLabel("ToDelete")

        assertEquals(listOf("tok_del_0", "tok_def", "tok_del_1"), manager.defaultDownloadInfoList.map { it.arcid })
    }

    // ═══════════════════════════════════════════════════════════
    // Start a selection / start all (audit 2026-12-18 T-10, L-G3)
    // ═══════════════════════════════════════════════════════════

    /** Six rows, newest first in the list as the screen shows them: r6 (FINISH) … r1. */
    private fun seedSixRows() {
        fixture.seedRows(
            downloadRow("r1", DownloadState.NONE, time = 100L),
            downloadRow("r2", DownloadState.FAILED, time = 200L),
            downloadRow("r3", DownloadState.FINISH, time = 300L),
            downloadRow("r4", DownloadState.NONE, time = 400L),
            downloadRow("r5", DownloadState.FAILED, time = 500L),
            downloadRow("r6", DownloadState.FINISH, time = 600L),
        )
    }

    /**
     * Lets the queue run out, one download at a time, and returns the order
     * the downloads ran in. (Each ends at once: these ids are not archive ids.)
     */
    private fun runOrder(): List<String> {
        val server = FakeArchiveServer(pageCount = 1)
        try {
            env.serve(server.baseUrl)
            awaitUntil(timeoutMs = 30_000, message = "the queue never drained: ${env.built}") { manager.isIdle }
        } finally {
            server.shutdown()
        }
        return env.built.toList()
    }

    private fun states() = manager.allDownloadInfoList.associate { it.arcid to it.state }

    @Test
    fun startRangeDownload_queuesTheSelectionInItsOrder_andLeavesTheRestAlone() {
        seedSixRows()
        DownloadResumeBanner.mark("r2", DownloadResumeBanner.Reason.PAUSED)
        DownloadResumeBanner.mark("r5", DownloadResumeBanner.Reason.PAUSED)

        // A selection also restarts a finished download; an unknown id is skipped.
        manager.startRangeDownload(listOf("r4", "r2", "gone", "r3"))

        assertEquals(
            mapOf(
                "r4" to DownloadState.DOWNLOAD, "r2" to DownloadState.WAIT, "r3" to DownloadState.WAIT,
                "r1" to DownloadState.NONE, "r5" to DownloadState.FAILED, "r6" to DownloadState.FINISH,
            ),
            states(),
        )
        runBlocking { manager.repo.awaitDbWrites() }
        assertEquals(
            mapOf("r4" to DownloadState.DOWNLOAD, "r2" to DownloadState.WAIT, "r3" to DownloadState.WAIT),
            runBlocking { fixture.dbRepo.observeDownloadStates().first() }.filterKeys { it in setOf("r4", "r2", "r3") },
        )
        assertEquals("only r5 is still offered back", DownloadResumeBanner.Snapshot.Paused(1), DownloadResumeBanner.consume())
        assertEquals(listOf("r4", "r2", "r3"), runOrder())
    }

    @Test
    fun startRangeDownload_withTheReverseOrderSetting_runsTheSelectionBackwards() {
        seedSixRows()
        DownloadSettings.setDownloadOrder(false)

        manager.startRangeDownload(listOf("r4", "r2", "r3"))

        assertEquals(listOf("r3", "r2", "r4"), runOrder())
    }

    @Test
    fun startRangeDownload_withNothingRestartable_startsNothing() {
        seedSixRows()
        fixture.start("r1")

        manager.startRangeDownload(listOf("r1", "gone"))

        assertEquals("the running download was not queued a second time", listOf("r1"), env.built)
        assertEquals(listOf("r1"), manager.activeArcids)
        assertEquals(listOf("r1"), runOrder())
    }

    @Test
    fun startAllDownload_queuesEveryIdleAndFailedRow_inListOrder_andSkipsFinishedOnes() {
        seedSixRows()
        DownloadResumeBanner.mark("r2", DownloadResumeBanner.Reason.PAUSED)

        manager.startAllDownload()

        assertEquals(
            mapOf(
                "r5" to DownloadState.DOWNLOAD, "r4" to DownloadState.WAIT, "r2" to DownloadState.WAIT,
                "r1" to DownloadState.WAIT, "r6" to DownloadState.FINISH, "r3" to DownloadState.FINISH,
            ),
            states(),
        )
        runBlocking { manager.repo.awaitDbWrites() }
        assertEquals(
            setOf("r5", "r4", "r2", "r1"),
            runBlocking { fixture.dbRepo.observeDownloadStates().first() }
                .filterValues { it == DownloadState.DOWNLOAD || it == DownloadState.WAIT }.keys,
        )
        assertEquals(DownloadResumeBanner.Snapshot.None, DownloadResumeBanner.consume())
        assertEquals(listOf("r5", "r4", "r2", "r1"), runOrder())
    }

    @Test
    fun startAllDownload_withTheReverseOrderSetting_runsFromTheBottomOfTheList() {
        seedSixRows()
        DownloadSettings.setDownloadOrder(false)

        manager.startAllDownload()

        assertEquals(listOf("r1", "r2", "r4", "r5"), runOrder())
    }

    @Test
    fun startAllDownload_withOnlyFinishedRows_startsNothing() {
        fixture.seedRows(downloadRow("done", DownloadState.FINISH, time = 1L))

        manager.startAllDownload()

        assertTrue(env.built.isEmpty())
        assertTrue(manager.isIdle)
        assertEquals(DownloadState.FINISH, manager.getDownloadState("done"))
    }

    @Test
    fun moveLabel_reordersTheLabels_andTheOrderSurvivesARestart() {
        // Stored with distinct times, as labels made at different moments have.
        runBlocking {
            listOf("A", "B", "C").forEachIndexed { i, name ->
                fixture.dbRepo.addDownloadLabel(com.lanraragi.reader.dao.DownloadLabel().apply { label = name; time = 100L + i })
            }
        }
        fixture.restart()
        assertEquals(listOf("A", "B", "C"), manager.labelList.map { it.label })

        manager.moveLabel(0, 2)

        assertEquals(listOf("B", "C", "A"), manager.labelList.map { it.label })
        runBlocking { manager.repo.awaitDbWrites() }
        fixture.restart()
        assertEquals(listOf("B", "C", "A"), manager.labelList.map { it.label })
    }

    /**
     * The "downloads at once" setting, through the screens' own entry points
     * (it replaced a scheduler test that filled the queue by hand).
     */
    @Test
    fun moreDownloadsThanTheLimit_runThatManyAndQueueTheRestInOrder() {
        DownloadSettings.setConcurrentDownloads(2)
        val ids = (1..6).map { "lim_$it" }
        fun states() = ids.map { manager.getDownloadState(it) }
        val running = DownloadState.DOWNLOAD
        val queued = DownloadState.WAIT
        val absent = DownloadState.INVALID

        fixture.start(*ids.take(5).toTypedArray())

        assertEquals(listOf(running, running, queued, queued, queued, absent), states())

        // A higher limit lets one more run on the next pass, not the whole queue.
        DownloadSettings.setConcurrentDownloads(3)
        fixture.start(ids[5])

        assertEquals(listOf(running, running, running, queued, queued, queued), states())
        assertEquals("one worker per running download", 3, env.built.size)
    }

    /** A rename used to write the whole row back, with the time the label had before the drag. */
    @Test
    fun renameLabel_afterAMove_keepsTheNewOrderAcrossARestart() {
        runBlocking {
            listOf("A" to 100L, "B" to 200L, "C" to 300L).forEach { (name, at) ->
                fixture.dbRepo.addDownloadLabel(com.lanraragi.reader.dao.DownloadLabel().apply { label = name; time = at })
            }
        }
        fixture.restart()

        manager.moveLabel(0, 2)
        manager.renameLabel("A", "Z")
        runBlocking { manager.repo.awaitDbWrites() }
        fixture.restart()

        assertEquals(listOf("B", "C", "Z"), manager.labelList.map { it.label })
        assertEquals("distinct times are kept as a set", listOf(100L, 200L, 300L), manager.labelList.map { it.time })
    }

    /**
     * Labels made in the same millisecond share a time. A drag between them
     * used to rotate equal values: nothing changed in Room and the order
     * reverted on the next start.
     */
    @Test
    fun moveLabel_betweenLabelsWithTheSameTime_survivesARestart() {
        runBlocking {
            listOf("A", "B", "C", "D").forEach { name ->
                fixture.dbRepo.addDownloadLabel(com.lanraragi.reader.dao.DownloadLabel().apply { label = name; time = 100L })
            }
        }
        fixture.restart()
        assertEquals("ties show in the order the labels were made", listOf("A", "B", "C", "D"), manager.labelList.map { it.label })

        manager.moveLabel(0, 2)
        runBlocking { manager.repo.awaitDbWrites() }
        fixture.restart()
        assertEquals(listOf("B", "C", "A", "D"), manager.labelList.map { it.label })

        manager.moveLabel(3, 1)
        runBlocking { manager.repo.awaitDbWrites() }
        fixture.restart()
        assertEquals(listOf("B", "D", "C", "A"), manager.labelList.map { it.label })
        assertEquals("no two labels share a time any more", 4, manager.labelList.map { it.time }.toSet().size)
    }

    // ═══════════════════════════════════════════════════════════
    // FGS budget pause (Android 15 dataSync 6h cap)
    // ═══════════════════════════════════════════════════════════

    /** One running, one queued and one idle download, through the real start path. */
    private fun seedSchedulerOwnedRows() {
        fixture.seedRows(downloadRow("tok_fgs_idle"))
        fixture.start("tok_fgs_active", "tok_fgs_waiting")
        assertEquals(DownloadState.DOWNLOAD, manager.getDownloadState("tok_fgs_active"))
        assertEquals(DownloadState.WAIT, manager.getDownloadState("tok_fgs_waiting"))
    }

    private fun assertPausedAndFlagged(arcids: List<String>) {
        // Running and queued downloads are both offered back by the banner...
        assertEquals(setOf("tok_fgs_active", "tok_fgs_waiting"), arcids.toSet())
        // ...and both were stopped resumably.
        assertEquals(DownloadState.NONE, manager.getDownloadState("tok_fgs_active"))
        assertEquals(DownloadState.NONE, manager.getDownloadState("tok_fgs_waiting"))
        assertEquals(DownloadState.NONE, manager.getDownloadState("tok_fgs_idle"))
        assertTrue(manager.isIdle)
        assertTrue(manager.activeArcids.isEmpty())
        // Nothing queued was promoted into the freed slot.
        assertEquals(listOf("tok_fgs_active"), env.built)
    }

    @Test
    fun pauseAllForSystemBudget_flagsRunningAndQueuedDownloadsForResumeBanner_andStopsThem() {
        DownloadResumeBanner.clear()
        seedSchedulerOwnedRows()

        manager.pauseAllForSystemBudget()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        val snapshot = DownloadResumeBanner.consume()
        assertTrue("Expected TimedOut, got $snapshot", snapshot is DownloadResumeBanner.Snapshot.TimedOut)
        assertPausedAndFlagged((snapshot as DownloadResumeBanner.Snapshot.TimedOut).arcids)
    }

    @Test
    fun pauseAllForSystemLimit_flagsRunningAndQueuedDownloadsForResumeBanner_andStopsThem() {
        DownloadResumeBanner.clear()
        seedSchedulerOwnedRows()

        manager.pauseAllForSystemLimit()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        val snapshot = DownloadResumeBanner.consume()
        assertTrue("Expected SystemLimited, got $snapshot", snapshot is DownloadResumeBanner.Snapshot.SystemLimited)
        assertPausedAndFlagged((snapshot as DownloadResumeBanner.Snapshot.SystemLimited).arcids)
    }

    @Test
    fun pauseAllForSystemBudget_withNothingActive_leavesBannerEmpty() {
        DownloadResumeBanner.clear()

        manager.pauseAllForSystemBudget()

        assertEquals(DownloadResumeBanner.Snapshot.None, DownloadResumeBanner.consume())
    }

    // ═══════════════════════════════════════════════════════════
    // Legacy imported-archive row purge (audit #69 feature removal)
    // ═══════════════════════════════════════════════════════════

    @Test
    fun purgeImportedArchiveRows_removesOnlyLegacyImportedRows() {
        val imported = DownloadInfo().apply {
            arcid = "tok_imported"
            title = "Legacy Imported"
            state = DownloadState.FINISH
            time = 100L
            archiveUri = "content://com.android.externalstorage.documents/document/primary%3Atest.cbz"
        }
        val normal = DownloadInfo().apply {
            arcid = "tok_normal"
            title = "Regular Download"
            state = DownloadState.FINISH
            time = 200L
        }
        fixture.seedRows(imported, normal)

        val purged = manager.purgeImportedArchiveRows()
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        assertEquals(1, purged)
        assertFalse(manager.containDownloadInfo("tok_imported"))
        assertTrue(manager.containDownloadInfo("tok_normal"))
    }

    // ── Tank card delete / group writes (audit 2026-10-04 REL-24) ──

    private fun finishedRow(id: String, t: Long) = DownloadInfo().apply {
        arcid = id
        title = id
        state = DownloadState.FINISH
        time = t
        serverProfileId = 1L
    }

    /** Captures the dirs [DownloadManager.deleteDownloadAndFiles] and the range form remove. */
    private fun recordDirDeletes(): MutableList<Pair<String, String?>> {
        val deleted = java.util.concurrent.CopyOnWriteArrayList<Pair<String, String?>>()
        manager.dirDeleter = { arcid, root -> deleted += arcid to root }
        return deleted
    }

    @Test
    fun deleteDownloadAndFiles_removesTheRowAndTheDirUnderItsStoredRoot() {
        fixture.seedRows(finishedRow("del_1", 100L).apply { downloadRootUri = "content://old-root" })
        val deleted = recordDirDeletes()

        manager.deleteDownloadAndFiles("del_1", deleteFiles = true)

        assertFalse(manager.containDownloadInfo("del_1"))
        // The root was captured before the row went.
        awaitUntil { deleted.isNotEmpty() }
        assertEquals(listOf("del_1" to "content://old-root"), deleted.toList())
        assertTrue(com.lanraragi.reader.settings.DownloadSettings.getRemoveImageFiles())
    }

    /**
     * "Delete with files" down to the disk (audit 2026-12-18 L-G9), through
     * the manager's own deleter and the process's allocator: the directory goes from the root the row was stored with, although
     * the row (and with it the stored root) is deleted first.
     */
    @Test
    fun deleteDownloadAndFiles_removesTheDirectoryFromTheRowsStoredRoot_andLeavesItsNeighbour() {
        val earlier = tmp.newFolder("earlier-location")
        val storedRoot = earlier.toURI().toString()
        fixture.seedRows(
            finishedRow("del_real", 100L).apply { downloadRootUri = storedRoot },
            finishedRow("del_other", 50L).apply { downloadRootUri = storedRoot },
        )
        val (dir, neighbour) = listOf("del_real" to "Vol 1", "del_other" to "Vol 2").map { (arcid, title) ->
            runBlocking { DownloadDirs.allocateGalleryDownloadDir(arcid, title, storedRoot) }!!.file.also {
                java.io.File(it, "00000001.jpg").writeBytes(ByteArray(10))
            }
        }

        manager.deleteDownloadAndFiles("del_real", deleteFiles = true)

        assertEquals("allocated under the stored root", earlier.canonicalFile, dir.parentFile.canonicalFile)
        awaitUntil(message = "the download's directory was never deleted") { !dir.exists() }
        assertTrue("another download's files stay", java.io.File(neighbour, "00000001.jpg").exists())
        runBlocking { manager.repo.awaitDbWrites() }
        assertEquals(listOf("del_other"), storedRows().map { it.arcid })
    }

    /**
     * The allocator lives as long as the process and used to keep the
     * repository it first saw: after the data module was replaced it went
     * on reading the old database.
     */
    @Test
    fun downloadDirs_askTheDataModuleOfTheMoment_notTheFirstOneTheySaw() {
        val root = tmp.newFolder("location").toURI().toString()
        fixture.seedRows(finishedRow("dd_1", 100L).apply { downloadRootUri = root })
        val dir = runBlocking { DownloadDirs.allocateGalleryDownloadDir("dd_1", "One", root) }
        assertEquals("One", dir?.file?.name)

        // Another data module over another database, with a pointer of its own.
        fixture.close()
        fixture = DownloadEngineFixture(context, env)
        fixture.seedRows(finishedRow("dd_2", 100L).apply { downloadRootUri = root })
        runBlocking { fixture.dbRepo.putDownloadDirname("dd_2", "Two") }

        assertNull("the first database's pointer is not in this one", runBlocking { DownloadDirs.findGalleryDownloadDir("dd_1", root) })
        assertEquals("Two", runBlocking { DownloadDirs.findGalleryDownloadDir("dd_2", root) }?.file?.name)
    }

    @Test
    fun deleteDownloadAndFiles_keepingFiles_onlyRemovesTheRow() {
        fixture.seedRows(finishedRow("del_2", 100L))
        val deleted = recordDirDeletes()

        manager.deleteDownloadAndFiles("del_2", deleteFiles = false)

        assertFalse(manager.containDownloadInfo("del_2"))
        assertFalse(com.lanraragi.reader.settings.DownloadSettings.getRemoveImageFiles())
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun resetAllReadingProgress_clearsEachDownloadsLocalPositionUnderItsSourceProfile() {
        fixture.seedRows(finishedRow("rp_a", 100L), finishedRow("rp_b", 101L).apply { serverProfileId = 2L })
        val cleared = java.util.concurrent.CopyOnWriteArrayList<Pair<String, Long>>()
        val sent = java.util.concurrent.CopyOnWriteArrayList<String>()
        val current = ServiceRegistry.dataModule
        ServiceRegistry.overrideForTest(
            network = stubNetworkModule(client = okhttp3.OkHttpClient()),
            data = object : com.lanraragi.reader.module.IDataModule by current {
                override val downloadReadingHooks = object :
                    DownloadReadingHooks by com.lanraragi.reader.NoOpDownloadReadingHooks {
                    override fun clearLocalProgress(arcid: String, sourceProfileId: Long) {
                        cleared += arcid to sourceProfileId
                    }

                    // Records the server step instead of sending it.
                    override suspend fun sendProgressReset(baseUrl: String, arcid: String, put: suspend () -> Unit) {
                        sent += arcid
                    }
                }
            },
        )

        manager.resetAllReadingProgress()

        com.lanraragi.reader.awaitUntil { cleared.size == 2 && sent.isNotEmpty() }
        assertEquals(setOf("rp_a" to 1L, "rp_b" to 2L), cleared.toSet())
        assertTrue("the active server's download is reset there too", "rp_a" in sent)
    }

    @Test
    fun deletingARow_dropsItsKeptChapters_andNoOtherArchives() {
        val store = com.lanraragi.reader.reading.ChapterStore.of(context)
        val toc = listOf(com.lanraragi.reader.client.api.data.LRRTocEntry(1, "One"))
        val rows = listOf("ch_a", "ch_b", "ch_c").map { finishedRow(it, 100L) }
        fixture.seedRows(*rows.toTypedArray())
        rows.forEach { store.update(1L, it.arcid, toc) }
        store.update(2L, "ch_a", toc)

        manager.deleteDownload("ch_a")
        assertTrue(store.read(1L, "ch_a").isEmpty())
        assertEquals(toc, store.read(1L, "ch_b"))
        assertEquals("the same archive on another server keeps its entry", toc, store.read(2L, "ch_a"))

        manager.deleteRangeDownload(listOf("ch_b"))
        assertTrue(store.read(1L, "ch_b").isEmpty())
        assertEquals(toc, store.read(1L, "ch_c"))
    }

    @Test
    fun deleteRangeDownloadAndFiles_removesRowsAndEachDir() {
        val rows = listOf(
            finishedRow("del_a", 100L).apply { downloadRootUri = "content://a" },
            finishedRow("del_b", 200L),
        )
        fixture.seedRows(*rows.toTypedArray())
        val deleted = recordDirDeletes()

        manager.deleteRangeDownloadAndFiles(rows, rows.map { it.arcid }, deleteFiles = true)

        assertFalse(manager.containDownloadInfo("del_a"))
        assertFalse(manager.containDownloadInfo("del_b"))
        awaitUntil { deleted.size == 2 }
        assertEquals(listOf("del_a" to "content://a", "del_b" to null), deleted.toList())
    }

    @Test
    fun moveDownloadOrder_rotatesTimesOfThePreMoveList() {
        val rows = mutableListOf(finishedRow("mv_a", 300L), finishedRow("mv_b", 200L), finishedRow("mv_c", 100L))
        fixture.seedRows(*rows.map { finishedRow(it.arcid, it.time) }.toTypedArray())
        runBlocking { manager.repo.awaitDbWrites() }

        manager.moveDownloadOrder(rows, 0, 2)
        // The adapter reorders its own list right after the call.
        rows.add(2, rows.removeAt(0))

        val dbRepo = ServiceRegistry.dataModule.downloadDbRepository
        val expected = mapOf("mv_a" to 100L, "mv_b" to 300L, "mv_c" to 200L)
        awaitUntil(message = "order never persisted") {
            runBlocking { dbRepo.getAllDownloadInfo() }
                .filter { it.arcid.startsWith("mv_") }
                .associate { it.arcid to it.time } == expected
        }
    }

    @Test
    fun changeLabel_withRoomDecodedCopies_movesTheLiveInstances() {
        manager.addLabel("SrcLabel")
        manager.addLabel("DstLabel")
        fixture.seedRows(finishedRow("cl_a", 300L).apply { label = "SrcLabel" })
        runBlocking { manager.repo.awaitDbWrites() }
        val live = manager.getDownloadInfo("cl_a")!!
        // The downloads screen hands over fresh Room decodes, not the live objects.
        val dbRepo = ServiceRegistry.dataModule.downloadDbRepository
        val copies = runBlocking { dbRepo.getAllDownloadInfo() }.filter { it.arcid == "cl_a" }
        assertNotSame(live, copies.single())

        manager.changeLabel(copies, "DstLabel")

        assertEquals("DstLabel", live.label)
        assertTrue(manager.getLabelDownloadInfoList("SrcLabel")!!.isEmpty())
        assertSame(live, manager.getLabelDownloadInfoList("DstLabel")!!.single())
        // A later scheduler persist of the live object must not revert the label.
        manager.repo.persistInfo(live)
        runBlocking { manager.repo.awaitDbWrites() }
        assertEquals("DstLabel", runBlocking { dbRepo.getAllDownloadInfo() }.single { it.arcid == "cl_a" }.label)
    }

    @Test
    fun moveDownloadOrder_appliesTheNewTimesToTheLiveObjects() {
        fixture.seedRows(finishedRow("mo_a", 300L), finishedRow("mo_b", 200L), finishedRow("mo_c", 100L))
        runBlocking { manager.repo.awaitDbWrites() }
        val dbRepo = ServiceRegistry.dataModule.downloadDbRepository
        val copies = runBlocking { dbRepo.getAllDownloadInfo() }
            .filter { it.arcid.startsWith("mo_") }
            .sortedByDescending { it.time }

        manager.moveDownloadOrder(copies, 0, 2)
        runBlocking { manager.repo.awaitDbWrites() }

        val expected = mapOf("mo_a" to 100L, "mo_b" to 300L, "mo_c" to 200L)
        assertEquals(expected, expected.keys.associateWith { manager.getDownloadInfo(it)!!.time })
        assertEquals(listOf("mo_b", "mo_c", "mo_a"), manager.repo.allInfoList.map { it.arcid })
        // A later persist of a live object must not undo the drag.
        manager.repo.persistInfo(manager.getDownloadInfo("mo_a")!!)
        runBlocking { manager.repo.awaitDbWrites() }
        assertEquals(
            expected,
            runBlocking { dbRepo.getAllDownloadInfo() }.filter { it.arcid.startsWith("mo_") }.associate { it.arcid to it.time },
        )
    }

    private fun tankGroupFailures(): MutableList<com.lanraragi.reader.event.TankSyncFailedEvent> {
        val events = java.util.concurrent.CopyOnWriteArrayList<com.lanraragi.reader.event.TankSyncFailedEvent>()
        testScope.launch { com.lanraragi.reader.event.AppEventBus.tankSyncFailedEvent.collect { events += it } }
        return events
    }

    @Test
    fun aForeignClaimCanReuseValidatedFilesBeforeFirstTagAndAfterCompletion() {
        val root = tmp.newFolder("share").toURI().toString()
        val row = finishedRow("book", 100L).apply { downloadRootUri = root }
        fixture.seedRows(row)
        val dir = runBlocking { DownloadDirs.allocateGalleryDownloadDir("book", "Book", root) }!!
        dir.file.resolve("00000001.jpg").writeBytes(byteArrayOf(-1, -40, -1, -32) + ByteArray(2048))
        assertTrue(DownloadDirMarker.write(dir, DownloadDirMarker.of(row, 1)))
        val plan = runBlocking { TankFillDispatcher.planFor(listOf(row.toArchive()), 2, manager) }
        assertEquals(1, plan.alreadyLocal)
        assertEquals(0, plan.queued)
        row.state = DownloadState.NONE
        runBlocking {
            fixture.dbRepo.putDownloadInfo(row)
            fixture.dbRepo.putTankGroup("TANK_2", 2, "Foreign", listOf(row.arcid))
        }
        awaitUntil { manager.tankGroupFor(row.arcid, 2) != null }
        row.state = DownloadState.FINISH
        runBlocking { fixture.dbRepo.putDownloadInfo(row) }
        awaitUntil { manager.tankGroupFor(row.arcid, 2)?.member(row) != null }
    }

    @Test
    fun aForeignClaimLegacyOwnerIsReadableWithoutWriteThrough() {
        val root = tmp.newFolder("legacy-zero").toURI().toString()
        val row = finishedRow("legacy", 100L).apply { downloadRootUri = root; serverProfileId = 0L }
        fixture.seedRows(row)
        val resolver = com.lanraragi.reader.reading.DownloadDirResolver
        runBlocking {
            val dir = DownloadDirs.allocateGalleryDownloadDir(row.arcid, "Book", root)!!
            dir.file.resolve("00000001.jpg").writeBytes(byteArrayOf(-1, -40, -1, -32) + ByteArray(2048))
            val archive = row.toArchive()
            assertEquals(0L, archive.serverProfileId)
            assertEquals(dir.file, resolver.localDownloadDir(context, archive))
            assertNull(resolver.hybridDownloadDir(archive, dir.file))
            assertNull(resolver.pendingDownloadDir(archive))
        }
    }

    @Test
    fun aForeignClaimCannotCreateAnEmptyGroupOrWriteThroughLegacyProfile() {
        val root = tmp.newFolder("legacy").toURI().toString()
        val row = finishedRow("pending", 100L).apply { downloadRootUri = root; state = DownloadState.NONE }
        fixture.seedRows(row)
        val dir = runBlocking { DownloadDirs.allocateGalleryDownloadDir(row.arcid, "Book", root) }!!
        dir.file.resolve("00000001.jpg").writeBytes(byteArrayOf(-1, -40, -1, -32) + ByteArray(2048))
        val archive = row.toArchive().copy(serverProfileId = 0L)
        val resolver = com.lanraragi.reader.reading.DownloadDirResolver
        runBlocking {
            assertNull(resolver.localDownloadDir(context, archive))
            assertNull(resolver.pendingDownloadDir(archive))
        }
        val plan = runBlocking { TankFillDispatcher.planFor(listOf(archive), 2, manager) }
        val res = context.resources
        val skipped = res.getQuantityString(com.lanraragi.reader.R.plurals.tank_fill_unreachable, 1, 1)
        assertEquals(skipped, TankFillDispatcher.feedback(res, plan))
        val partial = TankFillDispatcher.Plan(emptyList(), listOf("mine"), 0, 1)
        val queued = res.getQuantityString(com.lanraragi.reader.R.plurals.batch_download_queued, 1, 1)
        assertEquals("$queued\n$skipped", TankFillDispatcher.feedback(res, partial))
        TankFillDispatcher.dispatch(context, manager, plan, "TANK_2", "Blocked", 2, listOf(row.arcid))
        runBlocking {
            manager.repo.awaitDbWrites()
            assertNull(fixture.dbRepo.getTankGroup("TANK_2", 2))
        }
    }

    @Test
    fun aForeignClaimNeverRoutesAnActiveRowToTheOtherServersNotification() {
        fixture.seedRows(finishedRow("shared", 100L).apply { label = "Comics" })
        val repo = ServiceRegistry.dataModule.downloadDbRepository
        runBlocking {
            manager.repo.awaitDbWrites()
            repo.putTankGroup("TANK_1", 1, "Owned", listOf("other"))
            repo.putTankGroup("TANK_1", 2, "Foreign", listOf("shared", "other"))
        }
        awaitUntil { manager.tankGroupFor("other", 2)?.name == "Foreign" }
        assertNull(manager.tankGroupFor("shared"))
        val foreign = requireNotNull(manager.tankGroupFor("other", 2))
        assertNull(foreign.member(manager.getDownloadInfo("shared")))
        val row = requireNotNull(manager.getDownloadInfo("shared"))
        row.state = DownloadState.NONE
        val plan = runBlocking { TankFillDispatcher.planFor(listOf(row.toArchive()), 2, manager) }
        assertEquals(0, plan.queued)
        assertEquals(0, plan.alreadyLocal)
        assertEquals(1, plan.blocked)
        assertEquals("Owned", manager.tankGroupFor("other", 1)?.name)
    }

    @Test
    fun deletingATankLeavesSharedActiveWorkersAlone() {
        val shared = finishedRow("shared", 100L)
        fixture.seedRows(shared)
        val repo = ServiceRegistry.dataModule.downloadDbRepository
        runBlocking {
            manager.repo.awaitDbWrites()
            repo.putTankGroup("TANK_1", 1, "First", listOf("shared"))
            repo.putTankGroup("TANK_1", 2, "Other", listOf("shared"))
        }
        val active = manager.getDownloadInfo("shared")!!
        active.state = DownloadState.DOWNLOAD
        manager.scheduler.activeTasks.add(active)
        manager.deleteRangeDownload(listOf("shared"), listOf("TANK_1@1"))
        awaitUntil {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            runBlocking { ServiceRegistry.dataModule.downloadDbRepository.getTankGroup("TANK_1", 1L) == null }
        }
        runBlocking { manager.repo.awaitDbWrites() }
        assertEquals(DownloadState.DOWNLOAD, active.state)
        assertTrue(active in manager.scheduler.activeTasks)
    }

    @Test
    fun deleteRangeDownload_withTankCard_dropsMemberRowsAndGroupRow() {
        fixture.seedRows(finishedRow("tank_m1", 100L), finishedRow("tank_m2", 200L))
        val dbRepo = ServiceRegistry.dataModule.downloadDbRepository
        runBlocking {
            manager.repo.awaitDbWrites()
            dbRepo.putTankGroup("TANK_1", 1L, "Tank", listOf("tank_m1", "tank_m2"))
        }

        manager.deleteRangeDownload(listOf("tank_m1", "tank_m2"), listOf("TANK_1@1"))
        awaitUntil {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            runBlocking { ServiceRegistry.dataModule.downloadDbRepository.getTankGroup("TANK_1", 1L) == null }
        }
        runBlocking { manager.repo.awaitDbWrites() }

        assertFalse(manager.containDownloadInfo("tank_m1"))
        runBlocking {
            assertNull(dbRepo.getTankGroup("TANK_1", 1L))
            assertTrue(dbRepo.getAllDownloadInfo().none { it.arcid.startsWith("tank_m") })
        }
    }

    @Test
    fun deleteRangeDownload_failingTankWrite_postsTheGroupFailureEvent() {
        val events = tankGroupFailures()
        fixture.seedRows(finishedRow("tank_m1", 100L))
        val dbRepo = ServiceRegistry.dataModule.downloadDbRepository
        runBlocking {
            manager.repo.awaitDbWrites()
            dbRepo.putTankGroup("TANK_1", 1L, "Tank", listOf("tank_m1"))
        }
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_dissolve BEFORE DELETE ON TANK_DOWNLOAD_GROUP BEGIN SELECT RAISE(ABORT, 'injected'); END"
        )

        manager.deleteRangeDownload(listOf("tank_m1"), listOf("TANK_1@1"))
        awaitUntil {
            org.robolectric.shadows.ShadowLooper.idleMainLooper()
            events.isNotEmpty()
        }
        runBlocking { manager.repo.awaitDbWrites() }

        assertEquals(
            listOf(com.lanraragi.reader.event.TankSyncFailedEvent.Kind.DOWNLOAD_GROUP),
            events.map { it.kind },
        )
        runBlocking { assertNotNull("rolled back: the card is still there to delete again", dbRepo.getTankGroup("TANK_1", 1L)) }
    }

    @Test
    fun dissolveTankGroupAsync_failure_postsTheGroupFailureEvent() {
        val events = tankGroupFailures()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_dissolve BEFORE DELETE ON TANK_DOWNLOAD_GROUP BEGIN SELECT RAISE(ABORT, 'injected'); END"
        )
        runBlocking { ServiceRegistry.dataModule.downloadDbRepository.putTankGroup("TANK_1", 1L, "Tank", emptyList()) }

        manager.dissolveTankGroupAsync("TANK_1", 1L)

        awaitUntil { events.isNotEmpty() }
        assertEquals(com.lanraragi.reader.event.TankSyncFailedEvent.Kind.DOWNLOAD_GROUP, events.single().kind)
    }

    @Test
    fun purgeImportedArchiveRows_isIdempotentAndNoOpWithoutLegacyRows() {
        val normal = DownloadInfo().apply {
            arcid = "tok_only_normal"
            title = "Regular"
            state = DownloadState.FINISH
            time = 100L
        }
        fixture.seedRows(normal)

        assertEquals(0, manager.purgeImportedArchiveRows())
        assertTrue(manager.containDownloadInfo("tok_only_normal"))
    }

    private open class FakeDownloadInfoListener : DownloadInfoListener {
        override fun onChange() {}
        override fun onRenameLabel(from: String, to: String) {}
        override fun onUpdateLabels() {}
    }
}
