package com.lanraragi.reader.ui.scene.stats

import android.content.Context
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.stats.LibraryStatsSource
import com.lanraragi.reader.stats.TagCategories
import com.lanraragi.reader.stats.TagCategory
import com.lanraragi.reader.stats.TagCoverage
import com.lanraragi.reader.stats.TagStat
import com.lanraragi.reader.stubAppModule
import com.lanraragi.reader.ui.list.ListScreenState
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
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
import java.io.IOException

/** The library page's states: loading, what there is to analyse or why not, and the way back. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class LibraryStatsViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val scope = TestScope(dispatcher)

    private class FakeSource : LibraryStatsSource() {
        var stats = listOf(TagStat("female", "glasses", 3), TagStat("artist", "alice", 2))
        var coverage: CompletableDeferred<TagCoverage?> = CompletableDeferred(TagCoverage(10, 1))
        var error: Exception? = null
        val loads = mutableListOf<Boolean>()

        override suspend fun tags(conn: ServerConnection, force: Boolean): List<TagCategory> {
            loads += force
            error?.let { throw it }
            return TagCategories.group(stats)
        }

        override suspend fun coverage(conn: ServerConnection): TagCoverage? = coverage.await()
    }

    private val source = FakeSource()
    private val saved = SavedStateHandle()
    private var connection: ServerConnection? = ServerConnection(1L, "http://127.0.0.1:1", OkHttpClient())
    private var version = 1L

    private val viewModel by lazy {
        LibraryStatsViewModel(saved, source, { connection }, { version }, dispatcher)
    }

    private val state get() = viewModel.state.value
    private val page get() = state.page.items.single()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        val context: Context = ApplicationProvider.getApplicationContext()
        Settings.initialize(context)
        ServiceRegistry.initializeForTest(coroutine = CoroutineModule(), app = stubAppModule(context))
    }

    @After
    fun tearDown() = Dispatchers.resetMain()

    private fun shown() {
        viewModel.onShown(null)
        scope.advanceUntilIdle()
    }

    @Test
    fun theTagsDoNotWaitForTheSummary() = scope.runTest {
        source.coverage = CompletableDeferred()
        viewModel.onShown(null)
        runCurrent()
        advanceUntilIdle()

        assertEquals(LibraryRow.Summary(null, hideCompleted = false), page.rows.first())
        source.coverage.complete(TagCoverage(10, 1))
        advanceUntilIdle()
        assertEquals(LibraryRow.Summary(TagCoverage(10, 1), hideCompleted = false), page.rows.first())
    }

    @Test
    fun nothingToAnalyse_saysWhy() = scope.runTest {
        source.stats = emptyList()
        shown()
        assertEquals(LibraryState(ListScreenState.Empty, LibraryGap.NO_TAGS), state)

        // No answer about the archives is no reason to call the library empty.
        source.coverage = CompletableDeferred(null as TagCoverage?)
        viewModel.refresh()
        advanceUntilIdle()
        assertEquals(LibraryGap.NO_TAGS, state.gap)

        source.coverage = CompletableDeferred(TagCoverage(0, 0))
        viewModel.refresh()
        advanceUntilIdle()
        assertEquals(LibraryGap.NO_ARCHIVES, state.gap)

        connection = null
        viewModel.refresh()
        advanceUntilIdle()
        assertEquals(LibraryGap.NO_SERVER, state.gap)

        // Tags turn up: the page replaces the explanation.
        connection = ServerConnection(1L, "http://127.0.0.1:1", OkHttpClient())
        source.stats = listOf(TagStat("artist", "alice", 1))
        viewModel.refresh()
        advanceUntilIdle()
        assertNull(state.gap)
        assertEquals(listOf("artist"), page.categories)
    }

    @Test
    fun aFailedFirstLoadIsTheError_aFailedRefreshKeepsThePage() = scope.runTest {
        source.error = IOException("down")
        shown()
        assertTrue("state: $state", state.page is ListScreenState.Error)

        source.error = null
        viewModel.refresh()
        advanceUntilIdle()
        source.error = IOException("down again")
        viewModel.refresh()
        assertTrue(state.refreshing)
        advanceUntilIdle()

        assertEquals(2, page.categories.size)
        assertFalse(state.refreshing)
        assertTrue(viewModel.errors.first().isNotEmpty())
        assertEquals(listOf(false, true, true), source.loads)
    }

    @Test
    fun back_clearsTheFilter_thenLeavesTheCategory() = scope.runTest {
        shown()
        assertFalse(viewModel.canStepBack)
        viewModel.select("female")
        viewModel.filterBy("glass")
        advanceUntilIdle()
        assertEquals("female" to "glass", page.selected to page.filter)

        viewModel.stepBack()
        advanceUntilIdle()
        assertEquals("female" to "", page.selected to page.filter)
        assertTrue(viewModel.canStepBack)

        viewModel.stepBack()
        advanceUntilIdle()
        assertNull(page.selected)
        assertFalse(viewModel.canStepBack)
    }

    @Test
    fun comingBack_keepsThePlace_anotherServerStartsOver() = scope.runTest {
        shown()
        viewModel.select("artist")
        viewModel.filterBy("ali")
        advanceUntilIdle()

        shown()
        assertEquals("artist" to "ali", page.selected to page.filter)
        assertEquals(1, source.loads.size)

        version = 2L
        source.stats = listOf(TagStat("male", "beard", 1), TagStat("artist", "bob", 1))
        shown()
        assertEquals(null to "", page.selected to page.filter)
        assertEquals(listOf("male", "artist"), page.categories)
        assertEquals(2, source.loads.size)
    }

    @Test
    fun aRefreshWithoutCoverage_keepsTheSummary() = scope.runTest {
        shown()
        source.coverage = CompletableDeferred(null as TagCoverage?)
        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(LibraryRow.Summary(TagCoverage(10, 1), hideCompleted = false), page.rows.first())
    }

    @Test
    fun aCategoryTheRefreshEmptied_isLeft() = scope.runTest {
        shown()
        viewModel.select("artist")
        source.stats = listOf(TagStat("female", "glasses", 3))
        viewModel.refresh()
        advanceUntilIdle()

        assertNull(page.selected)
        assertFalse(viewModel.canStepBack)
    }

    /** The place survives the process: only the tags are loaded again. */
    @Test
    fun aRestoredScreen_opensWhereItWas() = scope.runTest {
        shown()
        viewModel.select("artist")
        advanceUntilIdle()

        val restored = LibraryStatsViewModel(saved, source, { connection }, { version }, dispatcher)
        restored.onShown { _, value -> "<$value>" }
        advanceUntilIdle()

        val shown = restored.state.value.page.items.single()
        assertEquals("artist", shown.selected)
        assertEquals("<alice>", (shown.rows.single() as LibraryRow.Rank).tag.label)
    }
}
