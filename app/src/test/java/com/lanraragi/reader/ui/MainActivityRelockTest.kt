package com.lanraragi.reader.ui

import com.lanraragi.framework.scene.SceneApplication
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.security.AppLockCredentials
import com.lanraragi.reader.settings.AppLockGate
import com.lanraragi.reader.ui.scene.SecurityScene
import com.lanraragi.reader.ui.scene.ServerConfigScene
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The real [MainActivity] puts its own lock prompt over a scene stack that
 * must not show: one restored after process death, and one that returns
 * from the background with a lock due.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SceneApplication::class)
class MainActivityRelockTest {

    @get:Rule val host = MainActivityHostRule()

    @Test
    fun `a stack restored after process death with a lock set ends up behind the lock screen`() {
        val first = host.launch().setup()
        ShadowLooper.idleMainLooper()
        assertEquals(listOf<Class<*>>(ServerConfigScene::class.java), first.get().sceneClasses())
        val saved = first.savedState()
        first.pause().stop().destroy()

        // The process died; meanwhile nothing changed but a lock is set.
        AppLockCredentials.setPattern("0147")
        AppLockGate.resetForTesting()
        val restored = host.launch().create(saved)
        ShadowLooper.idleMainLooper()

        // Already in onCreate, before the restored stack can be shown.
        assertEquals(
            listOf(ServerConfigScene::class.java, SecurityScene::class.java),
            restored.get().sceneClasses(),
        )
    }

    @Test
    fun `an unlocked stack that returns from the background with a lock due gets the lock prompt on top`() {
        installActiveServer("http://127.0.0.1:1")
        val controller = host.resumedOverHomeProbe()

        host.backgroundAndReturnWithALock(controller)

        assertEquals(
            listOf(HomeProbeScene::class.java, SecurityScene::class.java),
            controller.get().sceneClasses(),
        )
        assertEquals(SecurityScene::class.java, controller.get().topSceneClass)
    }
}
