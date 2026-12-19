package com.lanraragi.reader.ui.scene.gallery.list

import android.content.Context
import java.util.concurrent.atomic.AtomicInteger
import com.lanraragi.reader.inMemoryAppDatabase
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.awaitViewModelIdle
import com.lanraragi.reader.collectInto
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.QuickSearch
import com.lanraragi.reader.dao.QuickSearchRepository
import com.lanraragi.reader.ui.list.ListScreenState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executor
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/**
 * Unit tests for [QuickSearchViewModel].
 *
 * Uses Robolectric + a QuickSearchRepository over an in-memory Room database.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class QuickSearchViewModelTest {

    private lateinit var ctx: Context
    private lateinit var db: AppDatabase
    private lateinit var eventScope: CoroutineScope

    /** Room work waiting while [holdRoom] is set, so a test can close the screen mid-write. */
    private val heldRoomWork = LinkedBlockingQueue<Runnable>()

    @Volatile
    private var holdRoom = false

    private val gate = Executor { work -> if (holdRoom) heldRoomWork.add(work) else work.run() }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())

        ctx = ApplicationProvider.getApplicationContext()
        db = inMemoryAppDatabase(ctx, inlineExecutors = false) {
            setQueryExecutor(gate)
            setTransactionExecutor(gate)
        }

        eventScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    }

    @After
    fun tearDown() {
        eventScope.cancel()
        Dispatchers.resetMain()
        db.close()
    }

    private fun newVm() = QuickSearchViewModel({ QuickSearchRepository(db.browsingDao()) }, { ctx })

    private fun insertQuickSearch(name: String, time: Long): QuickSearch {
        return runBlocking {
            val qs = QuickSearch().apply {
                this.name = name
                this.time = time
            }
            qs.id = db.browsingDao().insertQuickSearch(qs)
            qs
        }
    }

    // ── loadQuickSearches ──────────────────────────────────────────

    @Test
    fun loadQuickSearches_populatesList() {
        insertQuickSearch("Search A", time = 100)
        insertQuickSearch("Search B", time = 200)

        val vm = newVm()
        vm.loadQuickSearches()

        awaitUntil { vm.state.value.items.size == 2 }
        assertEquals(2, vm.state.value.items.size)
    }

    @Test
    fun aFailedLoad_isTheScreensError_andDropsNoShownRow() {
        insertQuickSearch("Kept", time = 100)
        var broken = false
        val vm = QuickSearchViewModel(
            repository = { if (broken) error("database is gone") else QuickSearchRepository(db.browsingDao()) },
            appContext = { ctx },
        )
        vm.loadQuickSearches()
        awaitUntil { vm.state.value.items.size == 1 }

        broken = true
        vm.loadQuickSearches()

        awaitUntil { vm.state.value is ListScreenState.Error }
        assertEquals(listOf("Kept"), vm.state.value.items.map { it.name })
    }

    // ── deleteQuickSearch ──────────────────────────────────────────

    @Test
    fun deleteQuickSearch_removesItemAndEmitsDeletedEvent() {
        insertQuickSearch("Keep", time = 100)
        val qs2 = insertQuickSearch("Delete Me", time = 200)

        val vm = newVm()
        vm.loadQuickSearches()
        awaitUntil { vm.state.value.items.size == 2 }

        val events = vm.uiEvent.collectInto(eventScope)

        vm.deleteQuickSearch(qs2)
        awaitUntil { vm.state.value.items.size == 1 }

        assertEquals("Keep", vm.state.value.items[0].name)
        awaitUntil { events.isNotEmpty() }
        assertTrue("Should emit Deleted event",
            events.any { it is QuickSearchViewModel.QuickSearchUiEvent.Deleted })
    }

    @Test
    fun deleteQuickSearch_withNoCollector_keepsTheEventForTheNextView() {
        val qs = insertQuickSearch("Delete Me", time = 100)
        val vm = newVm()
        vm.loadQuickSearches()
        awaitUntil { vm.state.value.items.size == 1 }

        // The view is gone while the delete runs (the row leaves the list
        // at once; the event follows the database write).
        vm.deleteQuickSearch(qs)
        awaitViewModelIdle(vm)

        // The re-attached view still gets the result exactly once.
        val events = vm.uiEvent.collectInto(eventScope)
        awaitUntil { events.isNotEmpty() }
        assertEquals(1, events.size)
        assertTrue(events[0] is QuickSearchViewModel.QuickSearchUiEvent.Deleted)
    }

    @Test
    fun moveQuickSearch_persistsWhenTheScreenClosesMidWrite() {
        insertQuickSearch("A", time = 100)
        insertQuickSearch("B", time = 200)
        val store = ViewModelStore()
        val vm = scoped(store)
        vm.loadQuickSearches()
        awaitUntil { vm.state.value.items.size == 2 }

        holdRoom = true
        vm.moveQuickSearch(0, 1)
        closeScreenMidWrite(store)

        awaitUntil { runBlocking { db.browsingDao().getAllQuickSearch() }.map { it.name } == listOf("B", "A") }
    }

    private fun scoped(store: ViewModelStore): QuickSearchViewModel =
        ViewModelProvider(store, viewModelFactory { initializer { newVm() } })[QuickSearchViewModel::class.java]

    /** The write has reached Room; the scene is popped (ViewModel cleared) before Room runs it. */
    private fun closeScreenMidWrite(store: ViewModelStore) {
        val write = checkNotNull(heldRoomWork.poll(5, TimeUnit.SECONDS)) { "the write never reached Room" }
        store.clear()
        holdRoom = false
        write.run()
        while (true) heldRoomWork.poll()?.run() ?: break
    }

    // ── moveQuickSearch ────────────────────────────────────────────

    @Test
    fun moveQuickSearch_reordersListCorrectly() {
        insertQuickSearch("A", time = 100)
        insertQuickSearch("B", time = 200)
        insertQuickSearch("C", time = 300)

        val vm = newVm()
        vm.loadQuickSearches()
        awaitUntil { vm.state.value.items.size == 3 }

        // Move item from position 0 to position 2
        vm.moveQuickSearch(0, 2)

        // In-memory list is updated synchronously
        val names = vm.state.value.items.map { it.name }
        assertEquals(listOf("B", "C", "A"), names)
    }

    /** A drop where the drag began, or outside the list, moves nothing and writes nothing. */
    @Test
    fun moveQuickSearch_toItsOwnPlaceOrOutsideTheList_changesAndWritesNothing() {
        insertQuickSearch("A", time = 100)
        insertQuickSearch("B", time = 200)
        val repositoryUses = AtomicInteger()
        val vm = QuickSearchViewModel(
            repository = {
                repositoryUses.incrementAndGet()
                QuickSearchRepository(db.browsingDao())
            },
            appContext = { ctx },
        )
        vm.loadQuickSearches()
        awaitUntil { vm.state.value.items.size == 2 }
        awaitViewModelIdle(vm)
        val usesOfTheLoad = repositoryUses.get()

        for ((from, to) in listOf(0 to 0, 1 to 1, 0 to 2, 2 to 0, -1 to 1, 1 to -1)) {
            vm.moveQuickSearch(from, to)
            awaitViewModelIdle(vm)

            assertEquals("move $from to $to", listOf("A", "B"), vm.state.value.items.map { it.name })
            assertEquals("move $from to $to reached the repository", usesOfTheLoad, repositoryUses.get())
        }
    }

    // ── gallery-list drawer ────────────────────────────────────────

    @Test
    fun loadForDrawer_withTranslations_persistsRenamedEntries() {
        insertQuickSearch("artist:foo", time = 100)
        insertQuickSearch("plain", time = 200)

        val vm = newVm()
        var loaded: List<QuickSearch>? = null
        vm.loadForDrawer(showTranslations = true, translate = { "T-" + it[1] }) { loaded = it }

        awaitUntil { loaded != null }
        assertEquals(setOf("T-foo", "plain"), loaded!!.map { it.name }.toSet())
        val stored = runBlocking { db.browsingDao().getAllQuickSearch() }.map { it.name }.toSet()
        assertEquals(setOf("T-foo", "plain"), stored)
    }

    @Test
    fun loadForDrawer_withoutTranslations_rewritesNothing() {
        insertQuickSearch("artist:foo", time = 100)

        val vm = newVm()
        var loaded: List<QuickSearch>? = null
        vm.loadForDrawer(showTranslations = false, translate = { "T-" + it[1] }) { loaded = it }

        awaitUntil { loaded != null }
        assertEquals(listOf("artist:foo"), loaded!!.map { it.name })
        assertEquals(
            listOf("artist:foo"),
            runBlocking { db.browsingDao().getAllQuickSearch() }.map { it.name },
        )
    }

    @Test
    fun addQuickSearch_insertsThenCallsBack() {
        val vm = newVm()
        var added = false
        vm.addQuickSearch(QuickSearch().apply { name = "New" }) { added = true }

        awaitUntil { added }
        assertEquals(listOf("New"), runBlocking { db.browsingDao().getAllQuickSearch() }.map { it.name })
    }
}
