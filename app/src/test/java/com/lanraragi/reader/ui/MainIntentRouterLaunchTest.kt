package com.lanraragi.reader.ui

import android.app.Application
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import com.lanraragi.framework.scene.Announcer
import com.lanraragi.reader.ui.scene.SecurityScene
import com.lanraragi.reader.ui.scene.SolidScene
import com.lanraragi.reader.ui.scene.download.DownloadsScene
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A notification deep link that arrives while MainActivity's launch route is
 * still being decided (plan 2026-12-04 F6) waits, then goes behind the lock
 * screen the route calls for instead of opening its scene unlocked.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class MainIntentRouterLaunchTest {

    private val scheduler = TestCoroutineScheduler()
    private val decided = CompletableDeferred<LaunchState>()
    private val stage = FakeStage()
    private val router = MainIntentRouter(
        Robolectric.buildActivity(AppCompatActivity::class.java).get(),
        stage,
    )
    private val launch = LaunchCoordinator(
        CoroutineScope(StandardTestDispatcher(scheduler)),
        stateNow = { null },
        awaitState = { decided.await() },
        onReady = { if (!router.replayAfterLaunch()) stage.started += Announcer(MainLaunchMarker::class.java) },
    )

    private class MainLaunchMarker

    private inner class FakeStage : MainIntentRouter.Stage {
        val started = ArrayList<Announcer>()
        override val sceneCount: Int get() = started.size
        override val topSceneClass: Class<*>? get() = started.lastOrNull()?.clazz
        override fun startScene(announcer: Announcer) {
            started += announcer
        }
        override fun launchStateOrDefer(): LaunchState? = launch.stateOrDefer()
    }

    @Test
    fun `a deep link during the launch wait replays behind the lock screen`() {
        launch.begin()
        val args = Bundle().apply { putString("k", "v") }

        assertNull(router.onStartSceneFromIntent(DownloadsScene::class.java, args))
        assertEquals(emptyList<Announcer>(), stage.started)

        decided.complete(LaunchState(locked = true, configured = true))
        scheduler.advanceUntilIdle()

        val only = stage.started.single()
        assertEquals(SecurityScene::class.java, only.clazz)
        assertEquals(DownloadsScene::class.java.name, only.args!!.getString(SolidScene.KEY_TARGET_SCENE))
        assertEquals("v", only.args!!.getBundle(SolidScene.KEY_TARGET_ARGS)!!.getString("k"))
    }

    @Test
    fun `with nothing queued the decided launch starts the plain launch scene once`() {
        launch.begin()

        decided.complete(LaunchState(locked = false, configured = true))
        scheduler.advanceUntilIdle()

        assertEquals(listOf<Class<*>>(MainLaunchMarker::class.java), stage.started.map { it.clazz })
    }

    @Test
    fun `an unlocked configured route opens a deep link directly`() {
        decided.complete(LaunchState(locked = false, configured = true))
        launch.begin()
        scheduler.advanceUntilIdle()
        stage.started.clear()

        val announcer = router.onStartSceneFromIntent(DownloadsScene::class.java, null)

        assertEquals(DownloadsScene::class.java, announcer!!.clazz)
    }
}
