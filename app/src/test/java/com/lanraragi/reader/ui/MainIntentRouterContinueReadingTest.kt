package com.lanraragi.reader.ui

import android.app.Application
import com.lanraragi.reader.testArchive
import com.lanraragi.reader.stubNetworkModule
import androidx.core.content.IntentCompat
import kotlinx.coroutines.Dispatchers
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.module.NetworkMonitor
import com.lanraragi.reader.module.INetworkModule
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.inMemoryAppDatabase
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.scene.Announcer
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.appwidget.ContinueReadingWidget
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.dao.ProfileRepository
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.shortcuts.ContinueReadingShortcut
import com.lanraragi.reader.stubDataModule
import com.lanraragi.reader.ui.scene.gallery.list.GalleryListScene
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The consumer of the continue-reading deep link the widget and the launcher
 * shortcut send ([ContinueReadingWidget.continueIntent]): [MainIntentRouter]
 * hands the archive and its profile to [ContinueReadingLauncher] and still
 * builds the default scene stack underneath. The launcher's own outcomes
 * (stale target, tank) are covered by its test; here the reader it opens
 * shows which archive of which profile it was handed.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MainIntentRouterContinueReadingTest {

    @get:Rule val appState = AppStateResetRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var db: AppDatabase
    private lateinit var activity: AppCompatActivity
    private lateinit var router: MainIntentRouter
    private val started = ArrayList<Announcer>()

    private lateinit var history: HistoryRepository

    /** Bind arguments of every query Room ran. */
    private val queryArgs = CopyOnWriteArrayList<Any?>()

    private val stage = object : MainIntentRouter.Stage {
        override val sceneCount: Int get() = started.size
        override val topSceneClass: Class<*>? get() = started.lastOrNull()?.clazz
        override fun startScene(announcer: Announcer) {
            started += announcer
        }
        override fun launchStateOrDefer() = LaunchState(locked = false, configured = true)
    }

    @Before
    fun setUp() {
        Settings.initialize(context)
        db = inMemoryAppDatabase(context, inlineExecutors = false) {
            setQueryCallback({ _, args -> queryArgs.addAll(args) }, { it.run() })
        }
        history = HistoryRepository(db.archiveLocalStateDao(), db)
        val profiles = ProfileRepository(db.miscDao())
        // Opening an archive asks whether it is downloaded and whether there is a network.
        val downloads = DownloadDbRepository(db.archiveLocalStateDao(), db.downloadDao(), db, Dispatchers.Unconfined)
        val monitor = NetworkMonitor(context)
        ServiceRegistry.initializeForTest(
            coroutine = CoroutineModule(),
            network = object : INetworkModule by stubNetworkModule() {
                override val networkMonitor = monitor
            },
            data = object : IDataModule by stubDataModule() {
                override val historyRepository = history
                override val profileRepository = profiles
                override val downloadDbRepository = downloads
            },
        )
        runBlocking {
            profiles.insert(ServerProfile(id = PROFILE, name = "Home", url = "http://192.168.0.2:3000"))
            profiles.insert(ServerProfile(id = OTHER_PROFILE, name = "Away", url = "http://192.168.0.3:3000"))
        }
        queryArgs.clear()
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).get()
        router = MainIntentRouter(activity, stage)
    }

    @After
    fun tearDown() {
        awaitUntil { activity.lifecycleScope.coroutineContext.job.children.none() }
        db.close()
    }

    private fun startedScenes(): List<Class<*>> = started.map { it.clazz }

    /** [arcid] was read on [profile]; [pages] tells the rows apart in what the reader is opened with. */
    private fun read(arcid: String, profile: Long, pages: Int) = runBlocking {
        history.putHistoryInfo(
            testArchive(arcid = arcid, title = "Book", pagecount = pages, progress = 1, serverProfileId = profile),
        )
    }

    @Test(timeout = 30_000)
    fun `the deep link opens the reader on its archive of its profile, over the default stack`() {
        // The same archive on another server, and another archive on the link's server.
        read(ARCID, PROFILE, pages = 10)
        read(ARCID, OTHER_PROFILE, pages = 20)
        read(OTHER_ARCID, PROFILE, pages = 30)

        router.onUnrecognizedIntent(ContinueReadingWidget.continueIntent(context, ARCID, PROFILE))

        assertEquals("the main list is under the reader", listOf<Class<*>>(GalleryListScene::class.java), startedScenes())
        awaitUntil(message = "the reader was never started") { shadowOf(activity).peekNextStartedActivity() != null }
        val reader = shadowOf(activity).nextStartedActivity
        assertEquals(GalleryActivity::class.java.name, reader.component!!.className)
        val opened = IntentCompat.getParcelableExtra(reader, GalleryActivity.KEY_ARCHIVE, Archive::class.java)!!
        assertEquals(Triple(ARCID, PROFILE, 10), Triple(opened.arcid, opened.serverProfileId, opened.pagecount))
        assertNull(ShadowToast.getLatestToast())
    }

    @Test
    fun `a deep link without an archive opens only the default stack`() {
        val link = ContinueReadingWidget.continueIntent(context, ARCID, PROFILE)
            .apply { removeExtra(ContinueReadingShortcut.KEY_ARCID) }

        router.onUnrecognizedIntent(link)

        assertNothingWasOpened()
    }

    @Test
    fun `a deep link without a profile opens only the default stack`() {
        val link = ContinueReadingWidget.continueIntent(context, ARCID, PROFILE)
            .apply { removeExtra(ContinueReadingShortcut.KEY_PROFILE_ID) }

        router.onUnrecognizedIntent(link)

        assertNothingWasOpened()
    }

    private fun assertNothingWasOpened() {
        assertEquals(listOf<Class<*>>(GalleryListScene::class.java), startedScenes())
        // The launcher starts its work on the activity's scope at once: none means it was not called.
        assertTrue(activity.lifecycleScope.coroutineContext.job.children.none())
        assertEquals(emptyList<Any?>(), queryArgs.toList())
        assertNull(shadowOf(activity).nextStartedActivity)
        assertNull(ShadowToast.getLatestToast())
    }

    private companion object {
        const val PROFILE = 7L
        const val OTHER_PROFILE = 8L
        val ARCID = "d".repeat(40)
        val OTHER_ARCID = "e".repeat(40)
    }
}
