package com.lanraragi.reader.ui.scene.download

import android.content.Context
import android.view.ContextThemeWrapper
import android.view.View
import androidx.collection.LruCache
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.collectInto
import com.lanraragi.reader.containedTestScope
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.ProfileRepository
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.domain.ArchiveDetail
import com.lanraragi.reader.download.DownloadManager
import com.lanraragi.reader.inMemoryAppDatabase
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.ui.list.SelectionModel
import com.lanraragi.reader.ui.scene.download.part.MyPageChangeListener
import com.lanraragi.reader.widget.PaginationIndicator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Unit tests for [DownloadsViewModel] — download list state, label switching,
 * search, pagination math, spider info cache, and
 * DownloadInfoListener -> sealed DownloadUiEvent forwarding.
 *
 * Uses Robolectric for Android Context + in-memory Room database. The
 * DownloadManager is constructed with a test CoroutineScope so that async
 * initialisation completes synchronously.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class DownloadsViewModelTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var testScope: CoroutineScope
    private lateinit var vm: DownloadsViewModel

    @Test
    fun inspectionFreezesSourceBeforeDispatchingToIo() {
        val live = com.lanraragi.reader.dao.DownloadInfo().apply { arcid = "a"; serverProfileId = 11 }
        val selection = vm.inspection(listOf(live, live))
        live.serverProfileId = 12
        assertEquals(11L, selection.rows.single().serverProfileId)
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()

        Settings.initialize(context)
        // Own the network module too: with a usable client the manager's
        // background rating sync would run into this test's data module.
        ServiceRegistry.initializeForTest(CoroutineModule(), network = stubNetworkModule())

        // Handler-bearing scope: see containedTestScope's KDoc.
        testScope = containedTestScope()

        SecureCredentialStore.initialize(context)
        SecureCredentialStore.initializeForTesting(context.getSharedPreferences("lrr_auth_vm_test", Context.MODE_PRIVATE))

        db = inMemoryAppDatabase(context)

        ShadowLooper.idleMainLooper()

        // Set up DataModule BEFORE constructing DownloadManager, because
        // DownloadRepository (in-memory layer) now calls
        // ServiceRegistry.dataModule.downloadDbRepository during init.
        // Use lateinit to break the circular dependency: DataModule needs
        // manager, but manager needs DataModule to exist during construction.
        lateinit var manager: DownloadManager
        ServiceRegistry.overrideForTest(
            data = object : IDataModule {
                override val searchHistoryRepository get() = throw UnsupportedOperationException("Not needed for these tests")
                override val downloadManager: DownloadManager get() = manager
                override val historyRepository get() =
                    com.lanraragi.reader.dao.HistoryRepository(db.archiveLocalStateDao(), db)
                override val profileRepository get() = ProfileRepository(db.miscDao())
                override val profileLookupCache get() = throw UnsupportedOperationException("not needed")
                override val quickSearchRepository get() =
                    com.lanraragi.reader.dao.QuickSearchRepository(db.browsingDao())
                override val favoritesRepository get() =
                    com.lanraragi.reader.dao.FavoritesRepository(db.archiveLocalStateDao(), db)
                // Unconfined decode dispatcher: these tests drive Room with
                // inline executors and assert list state synchronously after
                // ShadowLooper idling — the production Default hop would race.
                override val downloadDbRepository get() =
                    DownloadDbRepository(
                        db.archiveLocalStateDao(), db.downloadDao(), db,
                        Dispatchers.Unconfined
                    )
                override val archiveDetailCache get() = LruCache<String, ArchiveDetail>(10)
                override fun clearArchiveDetailCache() {}
            }
        )

        // On top of the data module above, as DownloadManagerTest does.
        installActiveServer("http://localhost:3000")

        // Now create the manager — its internal DownloadRepository will
        // find downloadDbRepository via ServiceRegistry.
        manager = DownloadManager(context, testScope)
        runBlocking { manager.awaitInitAsync() }
        ShadowLooper.idleMainLooper()

        // Unconfined like the decode dispatcher above: list state is asserted
        // synchronously after ShadowLooper idling.
        vm = DownloadsViewModel(computeDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        testScope.cancel()
        ShadowLooper.idleMainLooper()
        db.close()
        SecureCredentialStore.clear()
    }

    // ═══════════════════════════════════════════════════════════
    // B. Label switching
    // ═══════════════════════════════════════════════════════════

    @Test
    fun handleLabelRenamed_updatesCurrentLabel_whenMatching() {
        vm.selectLabel("Old Name")
        vm.handleLabelRenamed("Old Name", "New Name")
        assertEquals("New Name", vm.currentLabel.value)
    }

    @Test
    fun handleLabelRenamed_doesNotChange_whenNotMatching() {
        vm.selectLabel("Other Label")
        vm.handleLabelRenamed("Old Name", "New Name")
        assertEquals("Other Label", vm.currentLabel.value)
    }

    // ═══════════════════════════════════════════════════════════
    // D. Pagination math
    // ═══════════════════════════════════════════════════════════

    @Test
    fun adapterPositionForListIndex_paginated_mapsOnlyOnPageIndices() = runBlocking {
        // From PAGINATION_SIZE (500) the list pages; listIndexInPage alone is a
        // bare modulo, so an off-page index must map to null, not collide with
        // a visible row.
        val infos = (0 until 501).map { i ->
            DownloadInfo().apply {
                arcid = "page_$i"; title = "P$i"; label = null
                state = DownloadState.NONE; time = i.toLong()
            }
        }
        ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfoBatch(infos)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals(501, vm.downloadList.value.size)

        vm.setPageSize(100)
        vm.setIndexPage(2)

        assertEquals(150, vm.positionInList(50))
        assertEquals(50, vm.listIndexInPage(150))
        assertEquals(50, vm.adapterPositionForListIndex(150))
        assertNull(vm.adapterPositionForListIndex(50))
        assertNull(vm.adapterPositionForListIndex(250))
    }

    @Test
    fun positionInList_exactlyAtTheThreshold_pagesLikeTheAdapter() = runBlocking {
        val infos = (0 until 500).map { i ->
            DownloadInfo().apply {
                arcid = "edge_$i"; title = "E$i"; label = null
                state = DownloadState.NONE; time = i.toLong()
            }
        }
        ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfoBatch(infos)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals(500, vm.downloadList.value.size)

        vm.setPageSize(100)
        vm.setIndexPage(2)

        assertEquals(150, vm.positionInList(50))
        assertEquals(50, vm.listIndexInPage(150))
    }

    @Test
    fun listIndexOfArchive_findsTheRowByArcidNotByObject() = runBlocking {
        val infos = (0 until 3).map { i ->
            DownloadInfo().apply {
                arcid = "find_$i"; title = "F$i"; label = null
                state = DownloadState.NONE; time = i.toLong()
            }
        }
        ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfoBatch(infos)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val list = vm.downloadList.value
        val wanted = list[1].arcid!!

        // A deep link holds the manager's object, never the list's own decode.
        assertEquals(-1, list.indexOf(infos.single { it.arcid == wanted }))
        assertEquals(1, vm.listIndexOfArchive(wanted))
        assertEquals(-1, vm.listIndexOfArchive("not_there"))
    }

    @Test
    fun listIndexOfArchive_tankMemberFindsItsTankCard() = runBlocking {
        val infos = listOf("solo", "member_a", "member_b").mapIndexed { i, id ->
            DownloadInfo().apply {
                arcid = id; title = id; label = null
                state = DownloadState.FINISH; time = i.toLong()
            }
        }
        val repository = ServiceRegistry.dataModule.downloadDbRepository
        repository.putDownloadInfoBatch(infos)
        repository.putTankGroup("TANK_1", 0L, "Tank", listOf("member_a", "member_b"))
        awaitUntil { vm.tankCardIdFor("member_a") == "TANK_1" }

        val cardIndex = vm.downloadList.value.indexOfFirst { it.arcid == "TANK_1" }
        assertTrue(cardIndex >= 0)
        assertEquals(cardIndex, vm.listIndexOfArchive("member_b"))
    }

    @Test
    fun labelListingArchive_tankMemberIsOnTheDefaultList() = runBlocking {
        ServiceRegistry.dataModule.downloadDbRepository.putTankGroup("TANK_2", 0L, "Tank", listOf("member"))
        awaitUntil { vm.downloadManager.tankGroupFor("member") != null }

        assertNull(vm.labelListingArchive("member", "Comics"))
        assertEquals("Comics", vm.labelListingArchive("solo", "Comics"))
    }

    @Test
    fun updatePaginationIndicator_listShrankUnderThePage_movesToTheLastPage() = runBlocking {
        val infos = (0 until 501).map { i ->
            DownloadInfo().apply {
                arcid = "shrink_$i"; title = "S$i"; label = null
                state = DownloadState.NONE; time = i.toLong()
            }
        }
        ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfoBatch(infos)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        vm.setPageSize(100)
        vm.setIndexPage(9)
        val indicator = PaginationIndicator(ContextThemeWrapper(context, R.style.AppTheme))

        DownloadPaginationHelper(vm).updatePaginationIndicator(indicator, vm.downloadList.value, pageListener(9))

        assertEquals(6, vm.indexPage.value)
        assertEquals(View.VISIBLE, indicator.visibility)
    }

    @Test
    fun initPage_turnsToThePageHoldingThePosition() = runBlocking {
        val infos = (0 until 501).map { i ->
            DownloadInfo().apply {
                arcid = "jump_$i"; title = "J$i"; label = null
                state = DownloadState.NONE; time = i.toLong()
            }
        }
        ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfoBatch(infos)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        vm.setPageSize(100)
        val indicator = PaginationIndicator(ContextThemeWrapper(context, R.style.AppTheme))

        DownloadPaginationHelper(vm).initPage(350, vm.downloadList.value, null, indicator, pageListener(1))

        assertEquals(4, vm.indexPage.value)
        assertEquals(350, vm.positionInList(50))
    }

    private fun pageListener(startPage: Int) = MyPageChangeListener(startPage, 100, null, null).apply {
        pageChangeCallback = object : MyPageChangeListener.PageChangeCallback {
            override fun onPageChanged(newIndexPage: Int) = vm.setIndexPage(newIndexPage)
            override fun onPageSizeChanged(newPageSize: Int) = vm.setPageSize(newPageSize)
        }
    }

    // ═══════════════════════════════════════════════════════════
    // F. DownloadInfoListener -> sealed event forwarding
    // ═══════════════════════════════════════════════════════════

    @Test
    fun onRenameLabel_emitsLabelRenamedEvent() {
        val events = mutableListOf<DownloadUiEvent>()
        val collectScope = CoroutineScope(Dispatchers.Unconfined)
        val job = collectScope.launch {
            vm.downloadEvent.collect { events.add(it) }
        }

        vm.onRenameLabel("old", "new")

        assertTrue(events.size >= 1)
        val event = events.first()
        assertTrue(event is DownloadUiEvent.LabelRenamed)
        assertEquals("old", (event as DownloadUiEvent.LabelRenamed).from)
        assertEquals("new", event.to)

        job.cancel()
    }

    @Test
    fun onRenameLabel_withNoCollector_keepsTheEventForTheNextView() {
        // The Downloads view is stopped while a label is renamed elsewhere.
        vm.onRenameLabel("old", "new")

        val events = vm.downloadEvent.collectInto(testScope)

        assertEquals(listOf<DownloadUiEvent>(DownloadUiEvent.LabelRenamed("old", "new")), events)
    }

    @Test
    fun onChange_emitsLabelDeletedEvent() {
        val events = mutableListOf<DownloadUiEvent>()
        val collectScope = CoroutineScope(Dispatchers.Unconfined)
        val job = collectScope.launch {
            vm.downloadEvent.collect { events.add(it) }
        }

        vm.onChange()

        assertTrue(events.size >= 1)
        assertTrue(events.first() is DownloadUiEvent.LabelDeleted)

        job.cancel()
    }

    @Test
    fun onUpdateLabels_emitsLabelsChangedEvent() {
        val events = mutableListOf<DownloadUiEvent>()
        val collectScope = CoroutineScope(Dispatchers.Unconfined)
        val job = collectScope.launch {
            vm.downloadEvent.collect { events.add(it) }
        }

        vm.onUpdateLabels()

        assertTrue(events.size >= 1)
        assertTrue(events.first() is DownloadUiEvent.LabelsChanged)

        job.cancel()
    }

    // -------------------------------------------------------------------------
    // progressMap (tracker snapshots) and label filtering
    // -------------------------------------------------------------------------

    /**
     * Audit 2026-10-04 C17: the O(N) work of every emission runs on the
     * injected compute dispatcher (Default in production), not Main. Nothing
     * of the list may reach the screen while that dispatcher has run nothing.
     *
     * Not told apart here: the label filter running on Main after a grouping
     * that ran on the dispatcher. From outside that is the same as doing both
     * in one hop, which is allowed.
     */
    @Test
    fun `list grouping and label filter run on the compute dispatcher`() = runBlocking {
        // The dispatcher only queues; the test runs its work one piece at a time.
        val computeWork = java.util.concurrent.ConcurrentLinkedQueue<Runnable>()
        val stepped = object : kotlinx.coroutines.CoroutineDispatcher() {
            override fun dispatch(context: kotlin.coroutines.CoroutineContext, block: Runnable) {
                computeWork += block
            }
        }
        val repository = ServiceRegistry.dataModule.downloadDbRepository
        repository.putDownloadInfo(
            DownloadInfo().apply { arcid = "member"; title = "M"; label = null; state = DownloadState.FINISH; time = 3L }
        )
        repository.putTankGroup("TANK_C", 0L, "Tank", listOf("member"))
        val computeVm = DownloadsViewModel(computeDispatcher = stepped)
        try {
            var piecesRun = 0
            awaitUntil(message = "the grouping never arrived") {
                if (computeVm.tankMembers.value.isNotEmpty()) return@awaitUntil true
                computeWork.poll()?.let { it.run(); piecesRun++ }
                false
            }
            assertTrue("the grouping reached the screen without the compute dispatcher", piecesRun > 0)

            awaitUntil(message = "the filtered list never arrived") {
                computeWork.poll()?.run()
                computeVm.downloadList.value.any { it.arcid == "TANK_C" }
            }
        } finally {
            computeVm.downloadManager.removeDownloadInfoListener(computeVm)
            computeVm.viewModelScope.cancel()
        }
    }

    @Test
    fun `a restored selection is not pruned before Room's first list`() = runBlocking {
        val infoA = DownloadInfo().apply {
            arcid = "a"; title = "A"; label = null; state = DownloadState.NONE; time = 1L
        }
        ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfo(infoA)
        val saved = SavedStateHandle()
        SelectionModel(saved).apply { toggle("a"); toggle("gone") }

        val compute = StandardTestDispatcher()
        val restored = DownloadsViewModel(saved, compute)
        // The empty start value says nothing about which rows exist.
        restored.retainSelection(restored.downloadList.value)
        assertEquals(setOf("a", "gone"), restored.selection.checked)

        compute.scheduler.advanceUntilIdle()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        assertEquals(listOf("a"), restored.downloadList.value.map { it.arcid })
        restored.retainSelection(restored.downloadList.value)
        assertEquals(setOf("a"), restored.selection.checked)
    }

    @Test
    fun `downloadList filters by currentLabel`() = runBlocking {
        val dm = vm.downloadManager
        // Add one default-label and one "L1"-label info
        val infoA = DownloadInfo().apply {
            arcid = "a"; title = "A"; label = null; state = DownloadState.NONE; time = 1L
        }
        val infoB = DownloadInfo().apply {
            arcid = "b"; title = "B"; label = "L1"; state = DownloadState.NONE; time = 2L
        }
        dm.addLabel("L1")
        dm.addDownload(infoA.toArchive(), null)
        dm.addDownload(infoB.toArchive(), "L1")
        ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfo(infoA)
        ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfo(infoB)
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        // Default label → sees only A
        vm.selectLabel(null)
        vm.updateForLabel()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val defaultList = vm.downloadList.value
        assertTrue(defaultList.any { it.arcid == "a" })
        assertFalse(defaultList.any { it.arcid == "b" })

        // Switch to L1 → sees only B
        vm.selectLabel("L1")
        vm.updateForLabel()
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()
        val l1List = vm.downloadList.value
        assertTrue(l1List.any { it.arcid == "b" })
        assertFalse(l1List.any { it.arcid == "a" })
    }

    @Test
    fun `search results survive the next download-list emission`() = runBlocking {
        // The Room collector used to republish the whole label list on every
        // emission (starting with the one updateForLabel triggers), wiping the
        // search result the Downloads search had just set.
        val repo = ServiceRegistry.dataModule.downloadDbRepository
        fun row(id: String, artist: String, time: Long) = DownloadInfo().apply {
            arcid = id; title = "Title $id"; label = null; state = DownloadState.NONE
            this.time = time; simpleTags = arrayOf("artist:$artist")
        }
        repo.putDownloadInfo(row("hit", "wanted", 1L))
        repo.putDownloadInfo(row("miss", "other", 2L))
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        vm.updateForLabel()
        vm.search("artist:wanted")
        awaitUntil { vm.downloadList.value.map { it.arcid } == listOf("hit") }
        assertEquals(DownloadsFilter(query = "artist:wanted"), vm.filter.value)

        // Any later change to the downloads table re-emits the list; wait until
        // that emission has reached the ViewModel before asserting.
        repo.putDownloadInfo(row("miss", "other", 3L))
        awaitUntil { vm.backList.value.any { it.arcid == "miss" && it.time == 3L } }

        assertEquals(listOf("hit"), vm.downloadList.value.map { it.arcid })

        // A blank search shows the whole label again.
        vm.search("  ")
        assertEquals(DownloadsFilter(), vm.filter.value)
        assertEquals(setOf("hit", "miss"), vm.downloadList.value.map { it.arcid }.toSet())
    }

    @Test
    fun `a state filter applied during a search keeps the search`() = runBlocking {
        val repo = ServiceRegistry.dataModule.downloadDbRepository
        fun row(id: String, artist: String, state: DownloadState) = DownloadInfo().apply {
            arcid = id; title = "Title $id"; label = null; this.state = state
            time = id.hashCode().toLong(); simpleTags = arrayOf("artist:$artist")
        }
        repo.putDownloadInfo(row("hit-done", "wanted", DownloadState.FINISH))
        repo.putDownloadInfo(row("hit-idle", "wanted", DownloadState.NONE))
        repo.putDownloadInfo(row("miss-done", "other", DownloadState.FINISH))
        awaitUntil { vm.backList.value.size == 3 }

        vm.search("artist:wanted")
        vm.gotoFilterAndSort(com.lanraragi.reader.R.id.download_done)
        assertTrue("the pass spins the list", vm.filter.value.applying)
        awaitUntil { !vm.filter.value.applying }

        assertEquals(listOf("hit-done"), vm.downloadList.value.map { it.arcid })

        // Leaving the page drops the search and any pass still running.
        vm.gotoFilterAndSort(com.lanraragi.reader.R.id.download_done)
        vm.clearSearch()
        assertEquals(DownloadsFilter(), vm.filter.value)
        assertEquals(3, vm.downloadList.value.size)
    }

    /**
     * Audit 2026-12-18 V-E3: an order pass reads off the main thread and
     * lands later. One that "All" has replaced meanwhile must not put its
     * narrower list back.
     */
    @Test
    fun `an order pass that All replaced does not put its list back`() = runBlocking {
        val repo = ServiceRegistry.dataModule.downloadDbRepository
        fun row(id: String, state: DownloadState, time: Long) = DownloadInfo().apply {
            arcid = id; title = "Title $id"; label = null; this.state = state; this.time = time
        }
        repo.putDownloadInfo(row("done", DownloadState.FINISH, 1L))
        repo.putDownloadInfo(row("idle", DownloadState.NONE, 2L))
        awaitUntil { vm.backList.value.size == 2 }

        // The pass is on its way; its result needs the main thread, which this test holds.
        vm.gotoFilterAndSort(com.lanraragi.reader.R.id.download_done)
        vm.gotoFilterAndSort(com.lanraragi.reader.R.id.all)
        assertEquals(2, vm.downloadList.value.size)

        // Drain the ViewModel's cancelled continuation as well.
        ShadowLooper.runUiThreadTasksIncludingDelayedTasks()

        assertEquals(setOf("done", "idle"), vm.downloadList.value.map { it.arcid }.toSet())
        assertEquals(DownloadsFilter(), vm.filter.value)
    }

    @Test
    fun `a state filter stays on for every later list until All clears it`() = runBlocking {
        val repo = ServiceRegistry.dataModule.downloadDbRepository
        fun row(id: String, state: DownloadState, time: Long) = DownloadInfo().apply {
            arcid = id; title = "Title $id"; label = null; this.state = state; this.time = time
        }
        repo.putDownloadInfo(row("done", DownloadState.FINISH, 1L))
        repo.putDownloadInfo(row("idle", DownloadState.NONE, 2L))
        awaitUntil { vm.backList.value.size == 2 }

        vm.gotoFilterAndSort(com.lanraragi.reader.R.id.download_done)
        awaitUntil { !vm.filter.value.applying }
        assertEquals(listOf("done"), vm.downloadList.value.map { it.arcid })
        assertEquals(com.lanraragi.reader.R.id.download_done, vm.filter.value.order)

        // The table changes: the new list goes through the same filter.
        repo.putDownloadInfo(row("done-2", DownloadState.FINISH, 3L))
        repo.putDownloadInfo(row("idle-2", DownloadState.NONE, 4L))
        awaitUntil { vm.backList.value.size == 4 && vm.downloadList.value.size == 2 }
        assertEquals(setOf("done", "done-2"), vm.downloadList.value.map { it.arcid }.toSet())

        vm.gotoFilterAndSort(com.lanraragi.reader.R.id.all)
        assertEquals(DownloadsFilter(), vm.filter.value)
        assertEquals(4, vm.downloadList.value.size)
    }

    @Test
    fun latestSizePassOwnsScansAndClearsLoadingOnFailureOrExit() = runBlocking {
        val repo = ServiceRegistry.dataModule.downloadDbRepository
        repo.putDownloadInfoBatch(List(4) { i -> DownloadInfo().apply { arcid = "row$i"; time = i.toLong() } })
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val active = java.util.concurrent.atomic.AtomicInteger()
        val model = DownloadsViewModel(computeDispatcher = Dispatchers.Unconfined) { target ->
            active.incrementAndGet()
            try {
                when (reads.incrementAndGet()) {
                    in 1..10 -> kotlinx.coroutines.awaitCancellation()
                    15 -> error("directory unavailable")
                    in 11..14 -> target.arcid.last().digitToInt().toLong()
                    else -> kotlinx.coroutines.awaitCancellation()
                }
            } finally {
                active.decrementAndGet()
            }
        }
        awaitUntil { model.backList.value.size == 4 }
        repeat(10) { index ->
            model.gotoFilterAndSort(R.id.sort_by_file_size_desc)
            awaitUntil { reads.get() == index + 1 && active.get() == 1 }
            assertTrue(model.filter.value.applying)
        }
        model.gotoFilterAndSort(R.id.sort_by_file_size_asc)
        awaitUntil { !model.filter.value.applying }
        assertEquals(14, reads.get())
        assertEquals(List(4) { "row$it" }, model.downloadList.value.map { it.arcid })
        model.gotoFilterAndSort(R.id.sort_by_file_size_desc)
        awaitUntil { !model.filter.value.applying }
        assertEquals(15, reads.get())
        model.gotoFilterAndSort(R.id.sort_by_file_size_desc)
        awaitUntil { reads.get() == 16 }
        model.clearSearch()
        awaitUntil { active.get() == 0 }
        assertEquals(DownloadsFilter(), model.filter.value)
        model.gotoFilterAndSort(R.id.sort_by_file_size_desc)
        awaitUntil { reads.get() == 17 }
        model.viewModelScope.cancel()
        awaitUntil { active.get() == 0 && !model.filter.value.applying }
    }

    @Test
    fun largeSearchIsSupersededBySearchClearAndLabelChange() = runBlocking {
        val repo = ServiceRegistry.dataModule.downloadDbRepository
        repo.putDownloadInfoBatch(List(250) { i ->
            DownloadInfo().apply { arcid = "item$i"; title = "title$i"; time = i.toLong() }
        })
        awaitUntil { vm.backList.value.size == 250 }
        vm.search("title123")
        assertTrue(vm.filter.value.applying)
        vm.search("title220")
        awaitUntil { !vm.filter.value.applying }
        assertEquals("item220", vm.downloadList.value.single().arcid)
        vm.search("title124")
        vm.clearSearch()
        ShadowLooper.idleMainLooper()
        assertEquals(250, vm.downloadList.value.size)
        vm.search("title123")
        vm.selectLabel("empty")
        vm.updateForLabel()
        awaitUntil { vm.downloadList.value.isEmpty() && !vm.filter.value.applying }
    }
}
