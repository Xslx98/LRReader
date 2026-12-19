package com.lanraragi.reader.ui

import android.app.Application
import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.os.BundleCompat
import com.lanraragi.framework.scene.Announcer
import com.lanraragi.reader.archive.ListUrlBuilder
import com.lanraragi.reader.ui.scene.SecurityScene
import com.lanraragi.reader.ui.scene.ServerConfigScene
import com.lanraragi.reader.ui.scene.SolidScene
import com.lanraragi.reader.ui.scene.download.DownloadsScene
import com.lanraragi.reader.ui.scene.gallery.list.GalleryListScene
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

    // ── A gate scene (lock prompt, server config) is on top ──

    /** The stack once [top] is the only scene on it. */
    private fun showing(top: Class<*>) {
        stage.started.clear()
        stage.started += Announcer(top)
    }

    private fun startedScenes(): List<Class<*>> = stage.started.map { it.clazz }

    @Test
    fun `a deep link over the lock screen waits for the unlock`() {
        showing(SecurityScene::class.java)
        val args = Bundle().apply { putString("k", "v") }

        assertNull(router.onStartSceneFromIntent(DownloadsScene::class.java, args))
        // Scene transactions while the lock prompt stays on top replay nothing.
        router.maybeReplayPendingGateRequest()
        assertEquals(listOf<Class<*>>(SecurityScene::class.java), startedScenes())

        // Unlocked: the prompt left the stack.
        showing(MainLaunchMarker::class.java)
        router.maybeReplayPendingGateRequest()
        router.maybeReplayPendingGateRequest()

        assertEquals(listOf(MainLaunchMarker::class.java, DownloadsScene::class.java), startedScenes())
        assertEquals("v", stage.started.last().args!!.getString("k"))
    }

    @Test
    fun `a deep link over the server setup screen waits for the setup`() {
        showing(ServerConfigScene::class.java)

        assertNull(router.onStartSceneFromIntent(DownloadsScene::class.java, null))
        router.maybeReplayPendingGateRequest()
        assertEquals(listOf<Class<*>>(ServerConfigScene::class.java), startedScenes())

        // Set up: the setup screen left the stack.
        showing(MainLaunchMarker::class.java)
        router.maybeReplayPendingGateRequest()

        assertEquals(listOf(MainLaunchMarker::class.java, DownloadsScene::class.java), startedScenes())
    }

    @Test
    fun `shared text over the lock screen becomes a search after the unlock`() {
        showing(SecurityScene::class.java)
        val shared = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "word")

        router.onUnrecognizedIntent(shared)
        router.maybeReplayPendingGateRequest()
        assertEquals("nothing replays while still locked", listOf<Class<*>>(SecurityScene::class.java), startedScenes())

        showing(MainLaunchMarker::class.java)
        router.maybeReplayPendingGateRequest()
        router.maybeReplayPendingGateRequest()

        assertEquals(listOf(MainLaunchMarker::class.java, GalleryListScene::class.java), startedScenes())
        assertEquals("word", searchKeyword(stage.started.last()))
    }

    private fun searchKeyword(announcer: Announcer): String? {
        val args = announcer.args!!
        assertEquals(GalleryListScene.ACTION_LIST_URL_BUILDER, args.getString(GalleryListScene.KEY_ACTION))
        return BundleCompat.getParcelable(args, GalleryListScene.KEY_LIST_URL_BUILDER, ListUrlBuilder::class.java)!!.keyword
    }

    // ── One pending request: the latest ──

    @Test
    fun `shared text after a deep link over the lock screen replaces it`() {
        showing(SecurityScene::class.java)
        assertNull(router.onStartSceneFromIntent(DownloadsScene::class.java, null))
        router.onUnrecognizedIntent(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "word"))

        showing(MainLaunchMarker::class.java)
        router.maybeReplayPendingGateRequest()

        assertEquals(listOf(MainLaunchMarker::class.java, GalleryListScene::class.java), startedScenes())
        assertEquals("word", searchKeyword(stage.started.last()))
    }

    @Test
    fun `of shared text and then a deep link over the lock screen only the deep link opens`() {
        showing(SecurityScene::class.java)
        router.onUnrecognizedIntent(Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, "word"))
        assertNull(router.onStartSceneFromIntent(DownloadsScene::class.java, null))

        showing(MainLaunchMarker::class.java)
        router.maybeReplayPendingGateRequest()

        assertEquals(listOf(MainLaunchMarker::class.java, DownloadsScene::class.java), startedScenes())
    }

    /**
     * Defensive: should the gate ever leave an empty stack behind, the
     * replayed request is the first scene and goes behind the gate again.
     */
    @Test
    fun `a replay onto an empty stack goes behind the lock screen again`() {
        decided.complete(LaunchState(locked = true, configured = true))
        launch.begin()
        scheduler.advanceUntilIdle()
        showing(SecurityScene::class.java)
        assertNull(router.onStartSceneFromIntent(DownloadsScene::class.java, null))

        stage.started.clear()
        router.maybeReplayPendingGateRequest()

        val only = stage.started.single()
        assertEquals(SecurityScene::class.java, only.clazz)
        assertEquals(DownloadsScene::class.java.name, only.args!!.getString(SolidScene.KEY_TARGET_SCENE))
    }
}
