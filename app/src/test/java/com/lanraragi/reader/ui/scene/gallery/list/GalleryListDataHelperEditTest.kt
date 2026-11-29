package com.lanraragi.reader.ui.scene.gallery.list

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.appcompat.view.ContextThemeWrapper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.stubAppModule
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.widget.ListRefreshLayout
import com.lanraragi.reader.widget.StateListLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * [GalleryListDataHelper]'s in-place edits (a merge's removals and
 * provisional row, a deletion) while the scene renders [GalleryListViewModel.listState]
 * the way it does on a device: a main-thread emit runs the collector inline,
 * inside the edit. The adapter must then hear about each edit exactly once —
 * the notified size has to track the real size, or RecyclerView keeps stale
 * holders (a row shown twice, its neighbour missing) that no later reload of
 * the same rows repairs.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class GalleryListDataHelperEditTest {

    private lateinit var ctx: Context
    private lateinit var server: MockWebServer
    private lateinit var viewModel: GalleryListViewModel
    private lateinit var helper: GalleryListDataHelper
    private lateinit var adapter: CountingAdapter
    private var collector: CoroutineScope? = null

    private val query = GalleryListQuery(GalleryListLoader.SearchInputs(null, null), "title", "asc")

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        ctx = ApplicationProvider.getApplicationContext()
        Settings.initialize(ctx)
        AppearanceSettings.putGroupTanks(false)
        AppearanceSettings.putHideCompleted(false)
        server = MockWebServer()
        server.start()
        SecureCredentialStore.initialize(ctx)
        SecureCredentialStore.initializeForTesting(ctx.getSharedPreferences("list_edit_test", Context.MODE_PRIVATE))
        val client = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
        ServiceRegistry.initializeForTest(
            network = stubNetworkModule(client, File(ctx.cacheDir, "list-edit-test")),
            app = stubAppModule(ctx),
        )
        installActiveServer(server.url("").toString().removeSuffix("/"))

        server.enqueue(MockResponse().setBody(searchJson(ROWS)))
        viewModel = GalleryListViewModel()
        viewModel.loadList(GalleryLoadKind.Initial, query)
        awaitUntil(message = "the list never loaded") { viewModel.listState.value is GalleryListState.Content }

        helper = GalleryListDataHelper(NoOpCallback(query), viewModel)
        adapter = CountingAdapter { helper.size() }
        val themed = ContextThemeWrapper(ctx, R.style.AppTheme)
        val recyclerView = RecyclerView(themed).apply { layoutManager = LinearLayoutManager(themed) }
        helper.attach(stateList(themed), ListRefreshLayout(themed), recyclerView, adapter)
        adapter.notifiedCount = helper.size()
        // As GalleryListScene.collectFlow does: a Main.immediate collector,
        // which a main-thread emit resumes inline. A raw scope, not
        // containedTestScope(): that one is Unconfined, not Main.immediate.
        collector = CoroutineScope(Dispatchers.Main.immediate).also { scope ->
            scope.launch { viewModel.listState.collect { helper.render(it) } }
        }
    }

    @After
    fun tearDown() {
        collector?.cancel()
        Dispatchers.resetMain()
        SecureCredentialStore.clear()
        server.shutdown()
    }

    @Test
    fun `a merge of two non-adjacent rows notifies each removal once`() {
        val provisional = helper.data[0].copy(arcid = "TANK_1", title = "Tank")
        val below = helper.data[3]

        // GalleryTankMergeHelper.applyEndState for members at 0 and 2:
        // the lower one removed, the topmost replaced by the provisional row.
        helper.removeAt(2)
        assertEquals("notified size after the removal", helper.size(), adapter.notifiedCount)
        helper.replaceAt(0, provisional)

        assertEquals(ROWS - 1, helper.size())
        assertEquals("notified size after the merge", helper.size(), adapter.notifiedCount)
        assertEquals(listOf("TANK_1", arcid(1), below.arcid), helper.data.take(3).map { it.arcid })
    }

    @Test
    fun `an inserted row is notified once`() {
        helper.addAt(1, helper.data[0].copy(arcid = "TANK_1"))

        assertEquals(ROWS + 1, helper.size())
        assertEquals(helper.size(), adapter.notifiedCount)
    }

    @Test
    fun `a deleted row is notified once`() {
        helper.removeRow(arcid(4))

        assertEquals(ROWS - 1, helper.size())
        assertEquals(helper.size(), adapter.notifiedCount)
    }

    @Test
    fun `an edit rendered later by a paused collector notifies nothing more`() {
        // The list is covered (repeatOnLifecycle stopped the collector): the
        // edit lands now, its state is rendered when the list shows again.
        collector?.cancel()
        helper.removeAt(2)
        helper.render(viewModel.listState.value)

        assertEquals(ROWS - 1, helper.size())
        assertEquals(helper.size(), adapter.notifiedCount)
    }

    private fun stateList(context: Context): StateListLayout = StateListLayout(context).apply {
        listOf(R.id.state_progress, R.id.state_content, R.id.state_message).forEach { slot ->
            addView(View(context).apply { id = slot }, FrameLayout.LayoutParams(1, 1))
        }
    }

    private fun arcid(i: Int) = i.toString(16).padStart(40, '0')

    private fun searchJson(count: Int): String {
        val data = (0 until count).joinToString(",") { i ->
            """{"arcid":"${arcid(i)}","title":"Archive $i","tags":"","isnew":"false","extension":"zip",""" +
                """"filename":"${arcid(i)}.zip","pagecount":10,"progress":0,"lastreadtime":0}"""
        }
        return """{"data":[$data],"draw":1,"recordsFiltered":$count,"recordsTotal":$count}"""
    }

    /** Sums every insert / remove it is told about, as RecyclerView's own bookkeeping does. */
    private class CountingAdapter(private val size: () -> Int) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        var notifiedCount = 0

        init {
            registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
                override fun onItemRangeInserted(positionStart: Int, itemCount: Int) { notifiedCount += itemCount }
                override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) { notifiedCount -= itemCount }
                override fun onChanged() { notifiedCount = size() }
            })
        }

        override fun getItemCount() = size()
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(View(parent.context)) {}

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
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
        const val ROWS = 8
    }
}
