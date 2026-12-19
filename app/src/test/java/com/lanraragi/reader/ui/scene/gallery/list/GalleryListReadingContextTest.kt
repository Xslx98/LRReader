package com.lanraragi.reader.ui.scene.gallery.list

import android.content.Context
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.reading.ReadingContext
import com.lanraragi.reader.reading.ReadingContextStore
import com.lanraragi.reader.server.TankoubonSupportGate
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.stubAppModule
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * A tap on a row of the archive list publishes the reading context that
 * "continue to the next archive" resolves from (NextArchiveResolver): the
 * row's place in the list the user saw, the row before it, and the query and
 * list settings those rows came from. The list is a real one, loaded by the
 * scene's ViewModel from a server.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class GalleryListReadingContextTest {

    @get:Rule
    val appState = AppStateResetRule()

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val server = MockWebServer()
    private lateinit var baseUrl: String
    private lateinit var scene: GalleryListScene
    private lateinit var interactions: GalleryListInteractions

    /** The rows the server lists: archives, with one Tankoubon row at index 2. */
    private val rows = listOf(arcid(0), arcid(1), TANK, arcid(3), arcid(4))

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        Settings.initialize(ctx)
        // Tankoubon rows stay in the list only while the server folds them in.
        AppearanceSettings.putGroupTanks(true)
        AppearanceSettings.putHideCompleted(false)
        ReadingContextStore.clear()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path.orEmpty().startsWith("/api/search")) {
                    MockResponse().setBody(searchJson())
                } else {
                    MockResponse().setResponseCode(404)
                }
        }
        server.start()
        baseUrl = server.url("").toString().removeSuffix("/")
        val client = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
        ServiceRegistry.initializeForTest(
            network = stubNetworkModule(client, File(ctx.cacheDir, "list-reading-context-test")),
            app = stubAppModule(ctx),
        )
        installActiveServer(baseUrl, id = PROFILE)

        val query = GalleryListQuery(GalleryListLoader.SearchInputs(null, null), "title", "asc")
        val viewModel = GalleryListViewModel()
        viewModel.loadList(GalleryLoadKind.Initial, query)
        awaitUntil(message = "the list never loaded") { viewModel.listState.value is GalleryListState.Content }

        scene = GalleryListScene()
        scene.mHelper = GalleryListDataHelper(NoOpCallback(query), viewModel).apply { render(viewModel.listState.value) }
        scene.shownSearch.onLoaded(SHOWN)
        interactions = GalleryListInteractions(scene)
        // The setting as of the tap; a test changes it again before it taps.
        AppearanceSettings.putHideCompleted(true)
    }

    @After
    fun tearDown() {
        AppearanceSettings.putGroupTanks(true)
        AppearanceSettings.putHideCompleted(false)
        ReadingContextStore.clear()
        TankoubonSupportGate.clear()
        Dispatchers.resetMain()
        server.shutdown()
    }

    private fun tap(position: Int) {
        interactions.onItemClick(View(ctx), position)
    }

    private fun contextOf(anchor: String, index: Int, preceding: String?, hideCompleted: Boolean = true) =
        ReadingContext.OnlineSearch(
            sourceProfileId = PROFILE, sourceBaseUrl = baseUrl,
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
        TankoubonSupportGate.markFrom(baseUrl, LRRHttpException(404))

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
        const val PROFILE = 4L
        const val TANK = "TANK_1700000000"

        /** The query the scene's rows came from; not the scene's defaults, so each field shows. */
        val SHOWN = GalleryListViewModel.SearchParams(
            filter = "artist:someone", category = "SET_1700000001", sortby = "title", order = "asc",
            newonly = true, untaggedonly = true,
        )

        fun arcid(i: Int) = i.toString(16).padStart(40, '0')
    }
}
