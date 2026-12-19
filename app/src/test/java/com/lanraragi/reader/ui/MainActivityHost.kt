package com.lanraragi.reader.ui

import android.content.Intent
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.scene.SceneApplication
import com.lanraragi.framework.scene.SceneFactory
import com.lanraragi.framework.scene.SceneFragment
import com.lanraragi.framework.scene.StageActivity
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.installProfiles
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.security.AppLockCredentials
import com.lanraragi.reader.settings.AppLockGate
import com.lanraragi.reader.settings.UpdateSettings
import com.lanraragi.reader.stubAppModule
import com.lanraragi.reader.stubClientModule
import com.lanraragi.reader.stubDataModule
import com.lanraragi.reader.stubNetworkModule
import okhttp3.OkHttpClient
import org.junit.rules.ExternalResource
import org.junit.runner.Description
import org.junit.runners.model.Statement
import org.robolectric.Robolectric
import org.robolectric.android.controller.ActivityController
import org.robolectric.shadows.ShadowLooper
import java.io.IOException

/** A scene with nothing in it, for stacks whose real scenes would each need their own data fakes. */
class HomeProbeScene : SceneFragment()

/** A second empty scene: the target of a deep link. */
class LinkedProbeScene : SceneFragment()

/**
 * Runs the real [MainActivity] under Robolectric: settings, stub modules and
 * no way to the network, on the reset state of [AppStateResetRule]. No
 * server is set up unless the test installs one, so the plain launch scene
 * is the server setup screen (which needs nothing else). Every activity
 * started through [launch] is destroyed after the test and the app lock is
 * back in its fresh-process state.
 *
 * Use with `@Config(application = SceneApplication::class)`.
 */
class MainActivityHostRule : ExternalResource() {

    val context: SceneApplication get() = ApplicationProvider.getApplicationContext()
    private val appState = AppStateResetRule()
    private val controllers = ArrayList<ActivityController<MainActivity>>()

    override fun apply(base: Statement, description: Description): Statement =
        appState.apply(super.apply(base, description), description)

    override fun before() {
        Settings.initialize(context)
        // MainActivity's start-up checks (app update, advisories) must not reach the network from a test.
        UpdateSettings.putAutoCheckUpdates(false)
        val offline = OkHttpClient.Builder()
            .addInterceptor { chain -> throw IOException("no network in this test: ${chain.request().url.host}") }
            .build()
        ServiceRegistry.initializeForTest(
            coroutine = CoroutineModule(),
            network = stubNetworkModule(offline),
            data = stubDataModule(),
            client = stubClientModule(),
            app = stubAppModule(context),
        )
        installProfiles()
        AppLockGate.resetForTesting()
        for (probe in listOf(HomeProbeScene::class.java, LinkedProbeScene::class.java)) {
            SceneFactory.register(probe.name) { probe.getDeclaredConstructor().newInstance() }
            StageActivity.registerLaunchMode(probe, SceneFragment.LAUNCH_MODE_STANDARD)
        }
    }

    override fun after() {
        for (controller in controllers) {
            if (!controller.get().isDestroyed) controller.destroy()
        }
        controllers.clear()
        AppLockCredentials.setPattern(null)
        AppLockGate.resetForTesting()
    }

    /** A MainActivity not yet created, for [intent] (the launcher's MAIN by default). */
    fun launch(intent: Intent? = null): ActivityController<MainActivity> =
        Robolectric.buildActivity(MainActivity::class.java, intent).also { controllers += it }

    /**
     * A resumed, unlocked MainActivity whose only scene is [HomeProbeScene]
     * (opened through the in-app scene entry, with a server set up).
     */
    fun resumedOverHomeProbe(): ActivityController<MainActivity> {
        val opening = sceneIntent(HomeProbeScene::class.java)
        val controller = launch(opening).setup()
        ShadowLooper.idleMainLooper()
        check(controller.get().sceneClasses() == listOf<Class<*>>(HomeProbeScene::class.java)) {
            "expected the probe scene alone, got ${controller.get().sceneClasses()}"
        }
        return controller
    }

    /** An in-app `start_scene` intent for [scene] (the non-exported alias). */
    fun sceneIntent(scene: Class<*>): Intent = MainActivity.internalSceneIntent(context)
        .setAction(StageActivity.ACTION_START_SCENE)
        .putExtra(StageActivity.KEY_SCENE_NAME, scene.name)

    /**
     * A pattern lock is set and the app goes to the background and returns:
     * [controller]'s activity puts the lock prompt up as it resumes.
     */
    fun backgroundAndReturnWithALock(controller: ActivityController<MainActivity>) {
        AppLockCredentials.setPattern("0147")
        controller.pause().stop()
        AppLockGate.onAppBackgrounded()
        controller.start().resume()
        ShadowLooper.idleMainLooper()
    }

    /**
     * A pattern lock is set and the process dies: the returned activity is
     * created (not yet started) from [controller]'s saved state. It has
     * started its lock prompt, whose fragment transaction has not run yet.
     */
    fun recreateAfterProcessDeathWithALock(controller: ActivityController<MainActivity>): Recreated {
        val saved = controller.savedState()
        controller.pause().stop().destroy()
        AppLockCredentials.setPattern("0147")
        AppLockGate.resetForTesting()
        return Recreated(launch(controller.get().intent).create(saved), saved)
    }

    class Recreated(val controller: ActivityController<MainActivity>, private val saved: Bundle) {
        /** The rest of the way to the foreground; every queued transaction runs. */
        fun resume() {
            controller.start().postCreate(saved).resume()
            ShadowLooper.idleMainLooper()
        }
    }

    /** What a successful unlock does to a re-lock prompt: the gate opens and the prompt leaves the stack. */
    fun unlock(controller: ActivityController<MainActivity>) {
        val prompt = controller.get().supportFragmentManager.fragments
            .single { it is com.lanraragi.reader.ui.scene.SecurityScene } as SceneFragment
        AppLockGate.markUnlocked()
        prompt.finish()
        ShadowLooper.idleMainLooper()
    }
}

/**
 * The scenes on the stage whose transaction ran, bottom first. Scene tags
 * are the stage's running counter; scenes under the top one are detached,
 * so they are looked up by tag.
 */
fun MainActivity.sceneClasses(): List<Class<*>> =
    (0 until MAX_SCENE_TAG).mapNotNull { supportFragmentManager.findFragmentByTag(it.toString()) }
        .filterIsInstance<SceneFragment>().map { it.javaClass }

private const val MAX_SCENE_TAG = 64

/** Saved state of [controller]'s activity, as the system takes it before killing the process. */
fun ActivityController<MainActivity>.savedState(): Bundle = Bundle().also { saveInstanceState(it) }
