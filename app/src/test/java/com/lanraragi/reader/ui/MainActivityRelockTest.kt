package com.lanraragi.reader.ui

import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.scene.SceneApplication
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.security.AppLockCredentials
import com.lanraragi.reader.settings.AppLockGate
import com.lanraragi.reader.ui.scene.SecurityScene
import com.lanraragi.reader.ui.scene.ServerConfigScene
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
        prepareMainActivityHost(context)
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
