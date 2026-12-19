package com.lanraragi.reader.ui

import android.app.Application
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.IntentCompat
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.scene.Announcer
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.Settings
import com.lanraragi.reader.appwidget.ContinueReadingWidget
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.inMemoryAppDatabase
import com.lanraragi.reader.shortcuts.ContinueReadingShortcut
import com.lanraragi.reader.testArchive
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
 * builds the default scene stack underneath. What the launcher does with a
 * target (the reader it opens, a stale target, a tank) is its own test's;
 * here the reader's archive only tells which history row the router asked
 * for. The link arriving over the lock screen is MainActivityGateDeepLinkTest's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MainIntentRouterContinueReadingTest {

    @get:Rule val appState = AppStateResetRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var fixture: ContinueReadingFixture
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
        fixture = ContinueReadingFixture(
            context,
            inMemoryAppDatabase(context, inlineExecutors = false) {
                setQueryCallback({ _, args -> queryArgs.addAll(args) }, { it.run() })
            },
        )
        fixture.addProfile("Home", PROFILE)
        fixture.addProfile("Away", OTHER_PROFILE)
        queryArgs.clear()
        activity = Robolectric.buildActivity(AppCompatActivity::class.java).get()
        router = MainIntentRouter(activity, stage)
    }

    @After
    fun tearDown() {
        awaitUntil { activity.lifecycleScope.coroutineContext.job.children.none() }
        fixture.close()
    }

    private fun startedScenes(): List<Class<*>> = started.map { it.clazz }

    /** [arcid] was read on [profile]; [pages] tells the rows apart in what the reader is opened with. */
    private fun read(arcid: String, profile: Long, pages: Int) = runBlocking {
        fixture.history.putHistoryInfo(
            testArchive(arcid = arcid, title = "Book", pagecount = pages, progress = 1, serverProfileId = profile),
        )
    }

    @Test(timeout = 30_000)
    fun `the deep link hands its archive and its profile to the launcher, over the default stack`() {
        // The same archive on another server, and another archive on the link's server.
        read(ARCID, PROFILE, pages = 10)
        read(ARCID, OTHER_PROFILE, pages = 20)
        read(OTHER_ARCID, PROFILE, pages = 30)

        router.onUnrecognizedIntent(ContinueReadingWidget.continueIntent(context, ARCID, PROFILE))

        assertEquals("the main list is under the reader", listOf<Class<*>>(GalleryListScene::class.java), startedScenes())
        awaitUntil(message = "the reader was never started") { shadowOf(activity).peekNextStartedActivity() != null }
        val reader = shadowOf(activity).nextStartedActivity
        val opened = IntentCompat.getParcelableExtra(reader, GalleryActivity.KEY_ARCHIVE, Archive::class.java)!!
        assertEquals(Triple(ARCID, PROFILE, 10), Triple(opened.arcid, opened.serverProfileId, opened.pagecount))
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
