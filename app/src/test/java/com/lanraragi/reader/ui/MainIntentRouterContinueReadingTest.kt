package com.lanraragi.reader.ui

import android.app.Application
import android.content.Intent
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.scene.Announcer
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.R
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
 * (reader intent, stale target) are covered by its test; here its first
 * steps, the lookups in Room, show what it was handed.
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
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryCallback({ _, args -> queryArgs.addAll(args) }, { it.run() })
            .build()
        val history = HistoryRepository(db.archiveLocalStateDao(), db)
        val profiles = ProfileRepository(db.miscDao())
        ServiceRegistry.initializeForTest(
            data = object : IDataModule by stubDataModule() {
                override val historyRepository = history
                override val profileRepository = profiles
            },
        )
        runBlocking { profiles.insert(ServerProfile(id = PROFILE, name = "Home", url = "http://192.168.0.2:3000")) }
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

    @Test(timeout = 30_000)
    fun `the deep link hands its archive and profile to the launcher over the default stack`() {
        router.onUnrecognizedIntent(ContinueReadingWidget.continueIntent(context, ARCID, PROFILE))

        assertEquals("the main list is under the reader", listOf<Class<*>>(GalleryListScene::class.java), startedScenes())
        // No history row for the archive: the launcher looked both up and
        // reports the target as gone.
        awaitUntil { ShadowToast.getTextOfLatestToast() == context.getString(R.string.continue_reading_unavailable) }
        assertTrue("the profile lookup used the link's profile: $queryArgs", PROFILE in queryArgs)
        assertTrue("the history lookup used the link's archive: $queryArgs", ARCID in queryArgs)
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
        val ARCID = "d".repeat(40)
    }
}
