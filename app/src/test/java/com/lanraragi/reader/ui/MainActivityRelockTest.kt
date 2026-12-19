package com.lanraragi.reader.ui

import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.scene.SceneApplication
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
import com.lanraragi.reader.ui.scene.SecurityScene
import com.lanraragi.reader.ui.scene.ServerConfigScene
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.io.IOException

/**
 * A scene stack restored after process death must not show before the app
 * lock: the real [MainActivity], recreated from its saved state with a lock
 * set, ends up behind the lock screen.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SceneApplication::class)
class MainActivityRelockTest {

    @get:Rule val appState = AppStateResetRule()

    private val context = ApplicationProvider.getApplicationContext<SceneApplication>()

    @Before
    fun setUp() {
        Settings.initialize(context)
        // MainActivity's start-up checks (app update, tag translations) must not reach the network from a test.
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
        // No server yet: the launch scene is the setup screen.
        installProfiles()
    }

    @After
    fun tearDown() {
        AppLockGate.resetForTesting()
    }

    @Test
    fun `a stack restored after process death with a lock set ends up behind the lock screen`() {
        val first = Robolectric.buildActivity(MainActivity::class.java).setup()
        ShadowLooper.idleMainLooper()
        assertEquals(ServerConfigScene::class.java, first.get().topSceneClass)
        val saved = Bundle()
        first.saveInstanceState(saved).pause().stop().destroy()

        // The process died; meanwhile nothing changed but a lock is set.
        AppLockCredentials.setPattern("0147")
        AppLockGate.resetForTesting()
        val restored = Robolectric.buildActivity(MainActivity::class.java).create(saved)
        ShadowLooper.idleMainLooper()

        // Already in onCreate, before the restored stack can be shown.
        assertEquals(SecurityScene::class.java, restored.get().topSceneClass)
        assertEquals(2, restored.get().sceneCount)

        // Coming to the foreground checks again and must not stack a second lock screen.
        restored.start().postCreate(saved).resume()
        ShadowLooper.idleMainLooper()
        assertEquals(SecurityScene::class.java, restored.get().topSceneClass)
        assertEquals(2, restored.get().sceneCount)
    }
}
