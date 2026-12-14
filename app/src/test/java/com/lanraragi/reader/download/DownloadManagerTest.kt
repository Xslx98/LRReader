package com.lanraragi.reader.download

import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.awaitUntil
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.containedTestScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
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

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var manager: DownloadManager
    private lateinit var testScope: CoroutineScope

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

        // Initialize Settings (needed by DownloadSettings accessed from DownloadManager)
        Settings.initialize(context)

        // Initialize CoroutineModule for ServiceRegistry (needed by DownloadManager default scope)
        // Own the network module too: with a usable client the manager's
        // background rating sync would run into this test's data module.
        ServiceRegistry.initializeForTest(CoroutineModule(), network = stubNetworkModule())

        // Create a test scope that runs on the unconfined dispatcher for synchronous execution
        // Handler-bearing scope: see containedTestScope's KDoc for why the
        // handler is load-bearing (throwing fakes + fire-and-forget
        // coroutines would otherwise poison the whole suite).
        testScope = containedTestScope()

        // Initialize SecureCredentialStore — KeyStore unavailable under Robolectric,
        // but sActiveProfileId defaults to 0 which is fine for our tests.
        SecureCredentialStore.initialize(context)
        // In Robolectric, EncryptedSharedPreferences always fails — inject plain prefs.
        SecureCredentialStore.initializeForTesting(context.getSharedPreferences("lrr_auth_test", Context.MODE_PRIVATE))

        // Create in-memory Room database with synchronous executors so that
        // `suspend` DAO methods (which Room normally dispatches to its query
        // executor) resume on the calling thread. Combined with the
        // `Dispatchers.Unconfined` test scope below, this means the IO phase of
        // [DownloadManager.loadDataFromDb] completes on the test main thread,
        // which lets the main-thread publish step run inline (no looper drain
        // required) and lets `awaitInit` return immediately.
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

        // Provide a DataModule with downloadDbRepository so that
        // DownloadRepository (the in-memory layer) can resolve DB operations
        // through ServiceRegistry.
        ServiceRegistry.overrideForTest(
            data = object : com.lanraragi.reader.module.IDataModule {
                override val searchHistoryRepository get() = throw UnsupportedOperationException("not needed")
                override val downloadDbRepository get() =
                    DownloadDbRepository(
                        db.archiveLocalStateDao(), db.downloadDao(), db,
                        kotlinx.coroutines.Dispatchers.Unconfined
                    )
                override val downloadManager get() = throw UnsupportedOperationException("set after init")
                override val downloadReadingHooks = com.lanraragi.reader.reading.ReadingDownloadHooks(context)
                override val favouriteStatusRouter get() = throw UnsupportedOperationException("not needed")
                override val historyRepository get() = com.lanraragi.reader.dao.HistoryRepository(db.archiveLocalStateDao(), db)
                override val profileRepository get() = throw UnsupportedOperationException("not needed")
                override val profileLookupCache get() = throw UnsupportedOperationException("not needed")
                override val quickSearchRepository get() = throw UnsupportedOperationException("not needed")
                override val favoritesRepository get() = throw UnsupportedOperationException("not needed")
                override val archiveDetailCache get() = throw UnsupportedOperationException("not needed")
                override fun clearArchiveDetailCache() {}
            }
        )

        // Configure a fake server URL so LRRDownloadWorker can be constructed
        // (ensureDownload creates workers that check for a non-null server URL)
        installActiveServer("http://localhost:3000")

        // Drain any pending Handler callbacks from prior tests before creating manager
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        // Create the manager under test with test scope and wait for async init to complete
        manager = DownloadManager(context, testScope)
        kotlinx.coroutines.runBlocking { manager.awaitInitAsync() }

        // Drain the Handler.post from loadDataFromDb() listener notification
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
    }

    @After
    fun tearDown() {
        // Cancel all pending coroutines launched by DownloadManager (DB writes, etc.)
        // to prevent async operations from leaking into the next test.
        testScope.cancel()
        // Drain any pending Handler callbacks (e.g., from async reload)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        db.close()
        SecureCredentialStore.clear()
    }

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

        val freshManager = DownloadManager(context, testScope)
        kotlinx.coroutines.runBlocking { freshManager.awaitInitAsync() }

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

        val freshManager = DownloadManager(context, testScope)
        kotlinx.coroutines.runBlocking { freshManager.awaitInitAsync() }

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

        assertTrue(manager.containDownloadInfo("tok_2001"))
        // ensureDownload() may immediately promote WAIT -> DOWNLOAD
        val state = manager.getDownloadState("tok_2001")
        assertTrue(
            "Expected WAIT or DOWNLOAD, got $state",
            state == DownloadState.WAIT || state == DownloadState.DOWNLOAD
        )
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
        val existing = DownloadInfo().apply { arcid = "tok_2100"; title = "Old" }
        manager.addDownload(existing.toArchive(), null, DownloadState.NONE)
        val fresh = (1..5).map { i -> DownloadInfo().apply { arcid = "tok_21$i"; title = "New $i" } }

        manager.startDownloads(fresh.map { it.toArchive() } + existing.toArchive(), null)

        for (arcid in fresh.map { it.arcid } + "tok_2100") {
            val state = manager.getDownloadState(arcid)
            assertTrue(
                "$arcid: expected WAIT or DOWNLOAD, got $state",
                state == DownloadState.WAIT || state == DownloadState.DOWNLOAD
            )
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
        // Add a download first with STATE_NONE via addDownload
        val gallery = DownloadInfo().apply {
            arcid = "tok_2002"
            title = "Existing"
        }
        manager.addDownload(gallery.toArchive(), null, DownloadState.NONE)
        assertEquals(DownloadState.NONE, manager.getDownloadState("tok_2002"))

        // Now start it — should set to WAIT (ensureDownload may promote to DOWNLOAD)
        manager.startDownload(gallery.toArchive(), null)
        val state = manager.getDownloadState("tok_2002")
        assertTrue(
            "Expected WAIT or DOWNLOAD after restart, got $state",
            state == DownloadState.WAIT || state == DownloadState.DOWNLOAD
        )
    }

    @Test
    fun deleteDownload_removesFromAllLists() {
        val gallery = DownloadInfo().apply {
            arcid = "tok_2003"
            title = "To Delete"
        }
        manager.addDownload(gallery.toArchive(), null, DownloadState.NONE)
        assertTrue(manager.containDownloadInfo("tok_2003"))

        manager.deleteDownload("tok_2003")

        assertFalse(manager.containDownloadInfo("tok_2003"))
        assertNull(manager.getDownloadInfo("tok_2003"))
    }

    @Test
    fun stopAllDownload_stopsAllActive() {
        // Add some downloads in WAIT state
        for (i in 1..3) {
            val gallery = DownloadInfo().apply {
                arcid = "tok_$i"
                title = "Gallery $i"
            }
            manager.addDownload(gallery.toArchive(), null, DownloadState.NONE)
        }

        // Put them into wait state via startDownload
        for (i in 1..3) {
            val gallery = DownloadInfo().apply {
                arcid = "tok_$i"
                title = "Gallery $i"
            }
            manager.startDownload(gallery.toArchive(), null)
        }

        // A worker with no server behind it may already have failed; only the
        // rows that were still queued or running are the stop's to change.
        val before = (1..3).associate { "tok_$it" to manager.getDownloadState("tok_$it") }
        val live = before.filterValues { it == DownloadState.WAIT || it == DownloadState.DOWNLOAD }
        assertTrue("setup must leave something queued or running to stop", live.isNotEmpty())

        manager.stopAllDownload()

        for ((arcid, state) in before) {
            val expected = if (arcid in live) DownloadState.NONE else state
            assertEquals("$arcid (was $state)", expected, manager.getDownloadState(arcid))
        }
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

    @Test
    fun reload_clearsAndReloadsFromDb() {
        // Insert a download directly to DB (bypassing manager) so we have
        // guaranteed data to reload from.
        val info = DownloadInfo().apply {
            arcid = "tok_5004"
            title = "Reload Test"
            state = DownloadState.NONE
            time = System.currentTimeMillis()
        }
        runBlocking { ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfo(info) }

        // Reload — should pick up the DB-inserted download
        manager.reload()

        // With the Unconfined test scope and inline Room executors the reload
        // queue item and its publish run inline, so this normally returns on
        // the first check; the wait only guards against that changing.
        awaitUntil(timeoutMs = 5_000, message = "reload never published") { manager.containDownloadInfo("tok_5004") }

        // After reload, our download should be present (DB may also contain
        // data from prior tests since the in-memory DB is shared in the suite)
        assertTrue(
            "allDownloadInfoList should not be empty after reload",
            manager.allDownloadInfoList.isNotEmpty()
        )
        assertTrue(manager.containDownloadInfo("tok_5004"))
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
    fun addDownloadBatch_producesDateDescSortedAllList() {
        // Add items with deliberately non-sorted timestamps
        val timestamps = listOf(500L, 100L, 900L, 300L, 700L)
        val infos = timestamps.mapIndexed { i, ts ->
            DownloadInfo().apply {
                arcid = "tok_sort_$i"
                title = "Sort Test $i"
                state = DownloadState.NONE
                time = ts
            }
        }
        manager.addDownload(infos)
        // Drain the handler post from addDownload
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        val allList = manager.allDownloadInfoList
        assertEquals(5, allList.size)
        // Verify DATE_DESC order: newest first
        for (i in 0 until allList.size - 1) {
            assertTrue(
                "allDownloadInfoList not in DATE_DESC order at index $i: " +
                    "${allList[i].time} should >= ${allList[i + 1].time}",
                allList[i].time >= allList[i + 1].time
            )
        }
        // Verify exact expected order (timestamps 500, 100, 900, 300, 700
        // → DESC: 900(i=2), 700(i=4), 500(i=0), 300(i=3), 100(i=1))
        assertEquals(
            listOf("tok_sort_2", "tok_sort_4", "tok_sort_0", "tok_sort_3", "tok_sort_1"),
            allList.map { it.arcid }
        )
    }

    @Test
    fun addDownloadBatch_producesDateDescSortedPerLabelList() {
        manager.addLabel("SortLabel")

        val timestamps = listOf(200L, 800L, 400L, 600L)
        val infos = timestamps.mapIndexed { i, ts ->
            DownloadInfo().apply {
                arcid = "tok_lsort_$i"
                title = "Label Sort $i"
                label = "SortLabel"
                state = DownloadState.NONE
                time = ts
            }
        }
        manager.addDownload(infos)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        val labelList = manager.getLabelDownloadInfoList("SortLabel")!!
        assertEquals(4, labelList.size)
        for (i in 0 until labelList.size - 1) {
            assertTrue(
                "Per-label list not in DATE_DESC order at index $i",
                labelList[i].time >= labelList[i + 1].time
            )
        }
    }

    @Test
    fun changeLabel_maintainsSortOrder() {
        manager.addLabel("SourceLabel")
        manager.addLabel("DestLabel")

        // Add items to DestLabel with known timestamps
        val destInfos = listOf(900L, 300L).mapIndexed { i, ts ->
            DownloadInfo().apply {
                arcid = "tok_dest_$i"
                title = "Dest $i"
                label = "DestLabel"
                state = DownloadState.NONE
                time = ts
            }
        }
        manager.addDownload(destInfos)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        // Add an item to SourceLabel that should land between the two dest items
        val sourceInfo = DownloadInfo().apply {
            arcid = "tok_src"
            title = "Source Item"
            label = "SourceLabel"
            state = DownloadState.NONE
            time = 600L
        }
        manager.addDownload(listOf(sourceInfo))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        // Move the source item to DestLabel
        manager.changeLabel(listOf(manager.getDownloadInfo("tok_src")!!), "DestLabel")

        val destList = manager.getLabelDownloadInfoList("DestLabel")!!
        assertEquals(3, destList.size)
        for (i in 0 until destList.size - 1) {
            assertTrue(
                "DestLabel list not in DATE_DESC order at index $i: " +
                    "${destList[i].time} should >= ${destList[i + 1].time}",
                destList[i].time >= destList[i + 1].time
            )
        }
        // Verify the moved item landed in the middle (time=600 between 900 and 300)
        assertEquals("tok_src", destList[1].arcid)
    }

    @Test
    fun deleteLabel_maintainsSortOrderInDefaultList() {
        manager.addLabel("ToDelete")

        // Add items to default list with known timestamps
        val defaultGallery = DownloadInfo().apply {
            arcid = "tok_def"
            title = "Default Item"
        }
        manager.addDownload(defaultGallery.toArchive(), null, DownloadState.NONE)
        // Manually set time for deterministic ordering
        manager.getDownloadInfo("tok_def")!!.time = 500L

        // Add items to the label that will be deleted
        val labelInfos = listOf(800L, 200L).mapIndexed { i, ts ->
            DownloadInfo().apply {
                arcid = "tok_del_$i"
                title = "Delete Label Item $i"
                label = "ToDelete"
                state = DownloadState.NONE
                time = ts
            }
        }
        manager.addDownload(labelInfos)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        // Delete the label — items should merge into default list in sorted order
        manager.deleteLabel("ToDelete")

        val defaultList = manager.defaultDownloadInfoList
        assertEquals(3, defaultList.size)
        for (i in 0 until defaultList.size - 1) {
            assertTrue(
                "Default list not in DATE_DESC order at index $i: " +
                    "${defaultList[i].time} should >= ${defaultList[i + 1].time}",
                defaultList[i].time >= defaultList[i + 1].time
            )
        }
    }

    @Test
    fun insertSorted_handlesEqualTimestamps() {
        // Add items with the same timestamp — should not crash or corrupt order
        val infos = (0..4).map { i ->
            DownloadInfo().apply {
                arcid = "tok_eq_$i"
                title = "Equal Time $i"
                state = DownloadState.NONE
                time = 1000L // all same timestamp
            }
        }
        manager.addDownload(infos)
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        val allList = manager.allDownloadInfoList
        assertEquals(5, allList.size)
        // All timestamps equal — just verify no crash and all items present
        val arcids = allList.map { it.arcid }.toSet()
        assertEquals(
            setOf("tok_eq_0", "tok_eq_1", "tok_eq_2", "tok_eq_3", "tok_eq_4"),
            arcids
        )
    }

    // ═══════════════════════════════════════════════════════════
    // FGS budget pause (Android 15 dataSync 6h cap)
    // ═══════════════════════════════════════════════════════════

    /**
     * Seeds one running, one queued and one idle row as the scheduler owns
     * them (a running task sits in activeTasks, a queued one in waitList).
     * Seeded by hand: startDownload would spawn a real worker whose immediate
     * failure (unreachable test URL + Unconfined scope) can flip the state
     * before the pause runs.
     */
    private fun seedSchedulerOwnedRows() {
        for (id in listOf("tok_fgs_active", "tok_fgs_waiting", "tok_fgs_idle")) {
            val info = DownloadInfo().apply { arcid = id; title = id }
            manager.addDownload(info.toArchive(), null, DownloadState.NONE)
        }
        val rows = manager.allDownloadInfoList.associateBy { it.arcid }
        rows.getValue("tok_fgs_active").state = DownloadState.DOWNLOAD
        manager.scheduler.activeTasks.add(rows.getValue("tok_fgs_active"))
        rows.getValue("tok_fgs_waiting").state = DownloadState.WAIT
        manager.scheduler.waitList.add(rows.getValue("tok_fgs_waiting"))
    }

    private fun assertPausedAndFlagged(arcids: List<String>) {
        // Running and queued downloads are both offered back by the banner...
        assertEquals(setOf("tok_fgs_active", "tok_fgs_waiting"), arcids.toSet())
        // ...and both were stopped resumably.
        val rows = manager.allDownloadInfoList.associateBy { it.arcid }
        assertEquals(DownloadState.NONE, rows.getValue("tok_fgs_active").state)
        assertEquals(DownloadState.NONE, rows.getValue("tok_fgs_waiting").state)
        assertTrue(manager.scheduler.activeTasks.isEmpty())
        assertTrue(manager.scheduler.waitList.isEmpty())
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
        manager.addDownload(listOf(imported, normal))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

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
        val deleted = recordDirDeletes()
        manager.addDownload(listOf(finishedRow("del_1", 100L).apply { downloadRootUri = "content://old-root" }))

        manager.deleteDownloadAndFiles("del_1", deleteFiles = true)

        assertFalse(manager.containDownloadInfo("del_1"))
        // The root was captured before the row went.
        awaitUntil { deleted.isNotEmpty() }
        assertEquals(listOf("del_1" to "content://old-root"), deleted.toList())
        assertTrue(com.lanraragi.reader.settings.DownloadSettings.getRemoveImageFiles())
    }

    @Test
    fun deleteDownloadAndFiles_keepingFiles_onlyRemovesTheRow() {
        val deleted = recordDirDeletes()
        manager.addDownload(listOf(finishedRow("del_2", 100L)))

        manager.deleteDownloadAndFiles("del_2", deleteFiles = false)

        assertFalse(manager.containDownloadInfo("del_2"))
        assertFalse(com.lanraragi.reader.settings.DownloadSettings.getRemoveImageFiles())
        org.robolectric.shadows.ShadowLooper.idleMainLooper()
        assertTrue(deleted.isEmpty())
    }

    @Test
    fun resetAllReadingProgress_clearsEachDownloadsLocalPositionUnderItsSourceProfile() {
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
        manager.addDownload(listOf(finishedRow("rp_a", 100L), finishedRow("rp_b", 101L).apply { serverProfileId = 2L }))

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
        manager.addDownload(rows)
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
        val deleted = recordDirDeletes()
        val rows = listOf(
            finishedRow("del_a", 100L).apply { downloadRootUri = "content://a" },
            finishedRow("del_b", 200L),
        )
        manager.addDownload(rows)

        manager.deleteRangeDownloadAndFiles(rows, rows.map { it.arcid }, deleteFiles = true)

        assertFalse(manager.containDownloadInfo("del_a"))
        assertFalse(manager.containDownloadInfo("del_b"))
        awaitUntil { deleted.size == 2 }
        assertEquals(listOf("del_a" to "content://a", "del_b" to null), deleted.toList())
    }

    @Test
    fun moveDownloadOrder_rotatesTimesOfThePreMoveList() {
        val rows = mutableListOf(finishedRow("mv_a", 300L), finishedRow("mv_b", 200L), finishedRow("mv_c", 100L))
        manager.addDownload(rows.map { finishedRow(it.arcid, it.time) })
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
        manager.addDownload(listOf(finishedRow("cl_a", 300L).apply { label = "SrcLabel" }))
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
        manager.addDownload(listOf(finishedRow("mo_a", 300L), finishedRow("mo_b", 200L), finishedRow("mo_c", 100L)))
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
    fun deleteRangeDownload_withTankCard_dropsMemberRowsAndGroupRow() {
        manager.addDownload(listOf(finishedRow("tank_m1", 100L), finishedRow("tank_m2", 200L)))
        val dbRepo = ServiceRegistry.dataModule.downloadDbRepository
        runBlocking {
            manager.repo.awaitDbWrites()
            dbRepo.putTankGroup("TANK_1", 1L, "Tank", listOf("tank_m1", "tank_m2"))
        }

        manager.deleteRangeDownload(listOf("tank_m1", "tank_m2"), listOf("TANK_1"))
        runBlocking { manager.repo.awaitDbWrites() }

        assertFalse(manager.containDownloadInfo("tank_m1"))
        runBlocking {
            assertNull(dbRepo.getTankGroup("TANK_1"))
            assertTrue(dbRepo.getAllDownloadInfo().none { it.arcid.startsWith("tank_m") })
        }
    }

    @Test
    fun deleteRangeDownload_failingTankWrite_postsTheGroupFailureEvent() {
        val events = tankGroupFailures()
        manager.addDownload(listOf(finishedRow("tank_m1", 100L)))
        val dbRepo = ServiceRegistry.dataModule.downloadDbRepository
        runBlocking {
            manager.repo.awaitDbWrites()
            dbRepo.putTankGroup("TANK_1", 1L, "Tank", listOf("tank_m1"))
        }
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_dissolve BEFORE DELETE ON TANK_DOWNLOAD_GROUP BEGIN SELECT RAISE(ABORT, 'injected'); END"
        )

        manager.deleteRangeDownload(listOf("tank_m1"), listOf("TANK_1"))
        runBlocking { manager.repo.awaitDbWrites() }

        assertEquals(
            listOf(com.lanraragi.reader.event.TankSyncFailedEvent.Kind.DOWNLOAD_GROUP),
            events.map { it.kind },
        )
        runBlocking { assertNotNull("rolled back: the card is still there to delete again", dbRepo.getTankGroup("TANK_1")) }
    }

    @Test
    fun dissolveTankGroupAsync_failure_postsTheGroupFailureEvent() {
        val events = tankGroupFailures()
        db.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_dissolve BEFORE DELETE ON TANK_DOWNLOAD_GROUP BEGIN SELECT RAISE(ABORT, 'injected'); END"
        )
        runBlocking { ServiceRegistry.dataModule.downloadDbRepository.putTankGroup("TANK_1", 1L, "Tank", emptyList()) }

        manager.dissolveTankGroupAsync("TANK_1")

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
        manager.addDownload(listOf(normal))
        org.robolectric.shadows.ShadowLooper.idleMainLooper()

        assertEquals(0, manager.purgeImportedArchiveRows())
        assertTrue(manager.containDownloadInfo("tok_only_normal"))
    }

    private open class FakeDownloadInfoListener : DownloadInfoListener {
        override fun onReplace(newInfo: DownloadInfo, oldInfo: DownloadInfo) {}
        override fun onChange() {}
        override fun onRenameLabel(from: String, to: String) {}
        override fun onUpdateLabels() {}
    }
}
