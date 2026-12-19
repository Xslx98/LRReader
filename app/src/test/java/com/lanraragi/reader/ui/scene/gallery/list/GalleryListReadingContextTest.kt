package com.lanraragi.reader.ui.scene.gallery.list

import android.content.Context
import android.view.View
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.reading.ReaderServerHarness
import com.lanraragi.reader.reading.ReaderServerHarness.Companion.PROFILE
import com.lanraragi.reader.reading.ReaderServerHarness.Companion.arcid
import com.lanraragi.reader.reading.ReadingContext
import com.lanraragi.reader.reading.ReadingContextStore
import com.lanraragi.reader.server.TankoubonSupportGate
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.stubAppModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.MockResponse
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A tap on a row of the archive list publishes the reading context that
 * "continue to the next archive" resolves from (NextArchiveResolver): the
 * row's place in the list the user saw, the row before it, and the query and
 * list settings those rows came from. The list is a real one, loaded by the
 * scene's ViewModel from the harness's server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class GalleryListReadingContextTest {

    @get:Rule
    internal val harness = ReaderServerHarness()

    private lateinit var interactions: GalleryListInteractions
    private var groupTanksBefore = false
    private var hideCompletedBefore = false

    /** The rows the server lists: archives, with one Tankoubon row at index 2. */
    private val rows = listOf(arcid(0), arcid(1), TANK, arcid(3), arcid(4))

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        Settings.initialize(harness.context)
        groupTanksBefore = AppearanceSettings.getGroupTanks()
        hideCompletedBefore = AppearanceSettings.getHideCompleted()
        // Tankoubon rows stay in the list only while the server folds them in.
        AppearanceSettings.putGroupTanks(true)
        AppearanceSettings.putHideCompleted(false)
        ServiceRegistry.overrideForTest(app = stubAppModule(harness.context))
        harness.route("GET", Regex("/api/search")) { MockResponse().setBody(searchJson()) }

        val query = GalleryListQuery(GalleryListLoader.SearchInputs(null, null), "title", "asc")
        val viewModel = GalleryListViewModel()
        viewModel.loadList(GalleryLoadKind.Initial, query)
        awaitUntil(message = "the list never loaded") { viewModel.listState.value is GalleryListState.Content }

        val scene = GalleryListScene()
        scene.mHelper = GalleryListDataHelper(NoOpCallback(query), viewModel).apply { render(viewModel.listState.value) }
        scene.shownSearch.onLoaded(SHOWN)
        interactions = GalleryListInteractions(scene)
        // The setting as of the tap; a test changes it again before it taps.
        AppearanceSettings.putHideCompleted(true)
    }

    @After
    fun tearDown() {
        AppearanceSettings.putGroupTanks(groupTanksBefore)
        AppearanceSettings.putHideCompleted(hideCompletedBefore)
        Dispatchers.resetMain()
    }

    private fun tap(position: Int) {
        interactions.onItemClick(View(harness.context), position)
    }

    private fun contextOf(anchor: String, index: Int, preceding: String?, hideCompleted: Boolean = true) =
        ReadingContext.OnlineSearch(
            sourceProfileId = PROFILE, sourceBaseUrl = harness.url,
            filter = SHOWN.filter, category = SHOWN.category, sortby = SHOWN.sortby, order = SHOWN.order,
            newonly = SHOWN.newonly, untaggedonly = SHOWN.untaggedonly,
            anchorArcid = anchor, anchorIndex = index,
            groupbyTanks = true, hideCompleted = hideCompleted, precedingArcid = preceding,
        )

    @Test
    fun `a tapped row publishes its place, the row before it and the query the rows came from`() {
        tap(1)

        assertEquals(contextOf(arcid(1), index = 1, preceding = arcid(0)), ReadingContextStore.currentFor(arcid(1)))
    }

    @Test
    fun `the first row has no row before it`() {
        tap(0)

        assertEquals(contextOf(arcid(0), index = 0, preceding = null), ReadingContextStore.currentFor(arcid(0)))
    }

    @Test
    fun `a tank row counts as the row before, and anchors nothing itself`() {
        tap(2)
        assertNull("a tank row is not a reading target", ReadingContextStore.currentFor(TANK))

        tap(3)
        assertEquals(contextOf(arcid(3), index = 3, preceding = TANK), ReadingContextStore.currentFor(arcid(3)))
    }

    @Test
    fun `the list settings are read at the tap`() {
        AppearanceSettings.putHideCompleted(false)
        AppearanceSettings.putGroupTanks(false)

        tap(4)

        assertEquals(
            contextOf(arcid(4), index = 4, preceding = arcid(3), hideCompleted = false).copy(groupbyTanks = false),
            ReadingContextStore.currentFor(arcid(4)),
        )
    }

    @Test
    fun `a server without tankoubons is never asked to fold them`() {
        // Its tankoubon routes answered 404.
        TankoubonSupportGate.markFrom(harness.url, LRRHttpException(404))

        tap(1)

        assertEquals(
            contextOf(arcid(1), index = 1, preceding = arcid(0)).copy(groupbyTanks = false),
            ReadingContextStore.currentFor(arcid(1)),
        )
    }

    private fun searchJson(): String {
        val data = rows.joinToString(",") { id ->
            """{"arcid":"$id","title":"Row $id","tags":"","isnew":"false","extension":"zip",""" +
                """"filename":"$id.zip","pagecount":10,"progress":0,"lastreadtime":0}"""
        }
        return """{"data":[$data],"draw":1,"recordsFiltered":${rows.size},"recordsTotal":${rows.size}}"""
    }

    private class NoOpCallback(private val query: GalleryListQuery) : GalleryListDataHelper.Callback {
        override fun getHostContext(): Context? = null
        override fun currentQuery() = query
        override fun showSearchBar() = Unit
        override fun showActionFab() = Unit
        override fun getString(resId: Int) = ""
        override fun exitMultiSelect() = Unit
    }

    private companion object {
        val TANK = ReaderServerHarness.tankId(1_700_000_000)

        /** The query the scene's rows came from; not the scene's defaults, so each field shows. */
        val SHOWN = GalleryListViewModel.SearchParams(
            filter = "artist:someone", category = "SET_1700000001", sortby = "title", order = "asc",
            newonly = true, untaggedonly = true,
        )
    }
}
