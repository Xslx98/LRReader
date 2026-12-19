package com.lanraragi.reader.ui

import android.content.Context
import android.content.Intent
import com.lanraragi.framework.scene.SceneApplication
import com.lanraragi.framework.scene.SceneFactory
import com.lanraragi.framework.scene.SceneFragment
import com.lanraragi.framework.scene.StageActivity
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.ui.scene.download.DownloadsScene
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * The two things that keep another app from opening any scene through the
 * exported MainActivity: MainActivity applies the acceptance rule
 * ([SceneIntentAcceptanceTest] covers the rule itself) to the intents it is
 * handed, and the alias in-app senders use cannot be reached from outside.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = SceneApplication::class)
class SceneIntentEntryTest {

    @get:Rule val host = MainActivityHostRule()

    private val context: Context get() = host.context

    /** Created in place of DownloadsScene, the one scene other apps may name (it needs the download manager). */
    class DownloadsStandIn : SceneFragment()

    @Before
    fun setUp() {
        SceneFactory.register(DownloadsScene::class.java.name) { DownloadsStandIn() }
    }

    @After
    fun tearDown() {
        MainScenes.register()
    }

    /**
     * The scenes on the real MainActivity, showing [HomeProbeScene], after
     * it was handed [intent] through onNewIntent.
     */
    private fun scenesAfter(intent: Intent): List<Class<*>> {
        installActiveServer("http://127.0.0.1:1")
        val controller = host.resumedOverHomeProbe()

        controller.newIntent(intent)
        ShadowLooper.idleMainLooper()

        assertEquals(controller.get().sceneClasses().size, controller.get().sceneCount)
        return controller.get().sceneClasses()
    }

    private fun Intent.naming(scene: Class<*>): Intent =
        setAction(StageActivity.ACTION_START_SCENE).putExtra(StageActivity.KEY_SCENE_NAME, scene.name)

    private fun exported() = Intent(context, MainActivity::class.java)

    @Test
    fun `MainActivity refuses a registered scene off the allow list for an intent sent to its exported name`() {
        assertEquals(
            listOf<Class<*>>(HomeProbeScene::class.java),
            scenesAfter(exported().naming(LinkedProbeScene::class.java)),
        )
    }

    @Test
    fun `MainActivity opens an allow-listed scene for an intent sent to its exported name`() {
        assertEquals(
            listOf(HomeProbeScene::class.java, DownloadsStandIn::class.java),
            scenesAfter(exported().naming(DownloadsScene::class.java)),
        )
    }

    @Test
    fun `MainActivity opens any registered scene for an intent sent to the internal alias`() {
        assertEquals(
            listOf(HomeProbeScene::class.java, LinkedProbeScene::class.java),
            scenesAfter(MainActivity.internalSceneIntent(context).naming(LinkedProbeScene::class.java)),
        )
    }

    @Test
    fun `the manifest keeps the internal alias unreachable from other apps`() {
        val file = File("src/main/AndroidManifest.xml")
        assertTrue("run from the app module dir: ${file.absolutePath}", file.isFile)
        val doc = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
            .newDocumentBuilder().parse(file)
        val aliases = doc.getElementsByTagName("activity-alias")
        val alias = (0 until aliases.length).map { aliases.item(it) as Element }
            .single { it.getAttributeNS(ANDROID_NS, "name") == MainActivity.INTERNAL_SCENE_ENTRY }

        assertEquals("false", alias.getAttributeNS(ANDROID_NS, "exported"))
        assertEquals(MainActivity::class.java.name, alias.getAttributeNS(ANDROID_NS, "targetActivity"))
        assertEquals("another app must not be offered the alias", 0, alias.getElementsByTagName("intent-filter").length)
    }

    private companion object {
        const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
