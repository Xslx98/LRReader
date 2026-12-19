package com.lanraragi.reader.ui

import androidx.lifecycle.lifecycleScope
import com.lanraragi.reader.inMemoryAppDatabase
import androidx.room.Room
import com.lanraragi.framework.scene.SceneApplication
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.appwidget.ContinueReadingWidget
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.dao.ProfileRepository
import com.lanraragi.reader.ui.scene.SecurityScene
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast

/**
 * Deep links handed to the real MainActivity (onNewIntent) while the lock
 * prompt is up, or is on its way up: nothing opens before the unlock, and
 * what was asked for opens once after it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SceneApplication::class)
class MainActivityGateDeepLinkTest {

    @get:Rule val host = MainActivityHostRule()

    private lateinit var db: AppDatabase
    private lateinit var controller: ActivityController<MainActivity>
    private val activity get() = controller.get()

    @Before
    fun setUp() {
        installActiveServer("http://127.0.0.1:1", id = PROFILE)
        // The continue-reading link looks its target up in Room.
        db = inMemoryAppDatabase(host.context, inlineExecutors = false)
        val history = HistoryRepository(db.archiveLocalStateDao(), db)
        val profiles = ProfileRepository(db.miscDao())
        val installed = ServiceRegistry.dataModule
        ServiceRegistry.overrideForTest(
            data = object : IDataModule by installed {
                override val historyRepository = history
                override val profileRepository = profiles
            },
        )
        runBlocking { profiles.insert(ServerProfile(id = PROFILE, name = "Home", url = "http://127.0.0.1:1")) }
        controller = host.resumedOverHomeProbe()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private val home = HomeProbeScene::class.java
    private val linked = LinkedProbeScene::class.java
    private val lock = SecurityScene::class.java
    private val targetGone get() = host.context.getString(R.string.continue_reading_unavailable)

    /** The lock prompt is on the stack and its transaction has run. */
    private fun lockPromptShowing() {
        host.backgroundAndReturnWithALock(controller)
        assertEquals(listOf(home, lock), activity.sceneClasses())
    }

    /**
     * The lock prompt was started and its fragment transaction has not run
     * yet (here: a stack restored after process death, still in onCreate).
     */
    private fun lockPromptOnItsWay(): MainActivityHostRule.Recreated {
        val recreated = host.recreateAfterProcessDeathWithALock(controller)
        controller = recreated.controller
        assertEquals(2, activity.sceneCount)
        assertEquals("the prompt is not attached yet", listOf(home), activity.sceneClasses())
        return recreated
    }

    /** How many pieces of work run on the activity's scope: the continue-reading launcher starts one at once. */
    private fun scopeJobs(): Int = activity.lifecycleScope.coroutineContext.job.children.count()

    @Test
    fun `a scene link over the lock prompt opens once after the unlock`() {
        lockPromptShowing()

        controller.newIntent(host.sceneIntent(linked))
        ShadowLooper.idleMainLooper()
        assertEquals("nothing opens while locked", listOf(home, lock), activity.sceneClasses())

        host.unlock(controller)
        assertEquals(listOf(home, linked), activity.sceneClasses())
        assertEquals(2, activity.sceneCount)
    }

    @Test
    fun `a scene link arriving before the lock prompt is attached still waits for the unlock`() {
        val recreated = lockPromptOnItsWay()

        controller.newIntent(host.sceneIntent(linked))
        assertEquals("the link must not be started above the prompt", 2, activity.sceneCount)
        recreated.resume()
        assertEquals(listOf(home, lock), activity.sceneClasses())

        host.unlock(controller)
        assertEquals(listOf(home, linked), activity.sceneClasses())
        assertEquals(2, activity.sceneCount)
    }

    @Test(timeout = 30_000)
    fun `a continue-reading link over the lock prompt runs after the unlock`() {
        lockPromptShowing()
        val jobs = scopeJobs()

        controller.newIntent(ContinueReadingWidget.continueIntent(host.context, ARCID, PROFILE))
        assertEquals("the launcher must not run while locked", jobs, scopeJobs())
        ShadowLooper.idleMainLooper()
        assertNull(shadowOf(activity).nextStartedActivity)

        host.unlock(controller)
        // No history row for the archive: the launcher ran and reports the target as gone.
        awaitUntil(message = "the link never ran") { ShadowToast.getTextOfLatestToast() == targetGone }
        assertEquals(listOf(home), activity.sceneClasses())
    }

    @Test(timeout = 30_000)
    fun `a continue-reading link arriving before the lock prompt is attached still waits for the unlock`() {
        val recreated = lockPromptOnItsWay()
        val jobs = scopeJobs()

        controller.newIntent(ContinueReadingWidget.continueIntent(host.context, ARCID, PROFILE))
        assertEquals("the launcher must not run while locked", jobs, scopeJobs())
        recreated.resume()
        assertEquals(listOf(home, lock), activity.sceneClasses())
        assertNull(shadowOf(activity).nextStartedActivity)

        host.unlock(controller)
        awaitUntil(message = "the link never ran") { ShadowToast.getTextOfLatestToast() == targetGone }
    }

    private companion object {
        const val PROFILE = 7L
        val ARCID = "c".repeat(40)
    }
}
