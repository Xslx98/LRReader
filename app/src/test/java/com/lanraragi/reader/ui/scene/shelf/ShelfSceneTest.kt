package com.lanraragi.reader.ui.scene.shelf

import android.view.View
import android.widget.EditText
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import coil3.ImageLoader
import com.lanraragi.framework.scene.SceneApplication
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.dao.ShelfStore
import com.lanraragi.reader.inMemoryAppDatabase
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.module.IClientModule
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.testArchive
import com.lanraragi.reader.ui.MainActivityHostRule
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SceneApplication::class)
class ShelfSceneTest {
    @get:Rule val host = MainActivityHostRule()

    @Test
    fun shelfShowsOnlyActiveBooksAndQueueRemainsIndependentOfFiltersAndDismissal() {
        val db = inMemoryAppDatabase(host.context)
        val url = "http://127.0.0.1:1"
        val history = HistoryRepository(db.archiveLocalStateDao(), db)
        val store = history.shelf
        val data = object : IDataModule by ServiceRegistry.dataModule {
            override val historyRepository = history
            override val downloadDbRepository = DownloadDbRepository(db.archiveLocalStateDao(), db.downloadDao(), db)
        }
        val client = object : IClientModule by ServiceRegistry.clientModule {
            override val coverImageLoader = ImageLoader.Builder(host.context).build()
        }
        ServiceRegistry.overrideForTest(data = data, client = client)
        installActiveServer(url)
        val first = testArchive("a".repeat(40), "Morning", pagecount = 4, serverProfileId = 1)
        val second = first.copy(arcid = "b".repeat(40), title = "Evening")
        runBlocking {
            db.miscDao().insertServerProfile(ServerProfile(1, "A", url, true))
            db.miscDao().insertServerProfile(ServerProfile(2, "B", "https://other.example"))
            store.move(first, 1, store.tick())
            store.move(second, 2, store.tick())
            store.move(first.copy(serverProfileId = 2), 0, store.tick())
            store.add(1, ShelfStore.LATER, listOf(first, second))
        }
        val controller = host.launch(host.sceneIntent(ShelfScene::class.java)).setup()
        try {
            val activity = controller.get()
            val scene = activity.supportFragmentManager.fragments.filterIsInstance<ShelfScene>().single()
            val model = ViewModelProvider(scene)[ShelfViewModel::class.java]
            val root = scene.requireView()
            val adapter = root.findViewById<RecyclerView>(R.id.recycler_view).adapter as ShelfAdapter
            awaitUntil { adapter.itemCount == 2 }
            assertEquals(second.arcid, adapter.rows.items.first().book)
            val query = root.findViewById<EditText>(R.id.shelf_search)
            query.setText("MOR")
            assertEquals(1, adapter.itemCount)
            root.findViewById<View>(R.id.shelf_local).performClick()
            assertTrue(root.findViewById<View>(R.id.shelf_empty).isShown)
            root.findViewById<View>(R.id.shelf_queues).performClick()
            awaitUntil { model.page.value?.queue == ShelfStore.LATER && adapter.itemCount == 2 }
            assertEquals(first.arcid, adapter.rows.items.first().book)
            model.selection.toggle(first.arcid)
            assertTrue(scene.hasInSceneBack())
            scene.onBackPressed()
            assertFalse(scene.hasInSceneBack())
            model.transfer(ShelfStore.LATER, null, "Travel", setOf(first.arcid), true)
            awaitUntil { adapter.itemCount == 1 }
            val travel = model.page.value!!.state.queues.values.single { it.name == "Travel" }.queueId
            model.select(travel)
            awaitUntil { model.page.value?.queue == travel }
            assertEquals(first.arcid, adapter.rows.items.single().book)
            model.clear(model.page.value!!, R.string.clear_all)
            awaitUntil { adapter.itemCount == 0 }
            assertFalse(root.findViewById<View>(R.id.queue_resume).isEnabled)
            runBlocking {
                assertEquals(2, store.read(1).visible.size)
                assertEquals(1, store.read(2).visible.size)
            }
        } finally {
            controller.pause().stop().destroy()
            client.coverImageLoader.shutdown()
            db.close()
        }
    }
}
