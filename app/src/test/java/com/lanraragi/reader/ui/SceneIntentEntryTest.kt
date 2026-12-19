package com.lanraragi.reader.ui

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.scene.SceneApplication
import com.lanraragi.framework.scene.StageActivity
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.ui.scene.download.DownloadsScene
import com.lanraragi.reader.ui.scene.history.HistoryScene
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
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

    @get:Rule val appState = AppStateResetRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    /**
     * Whether the real MainActivity, showing its main list, started a scene
     * when handed [intent] through onNewIntent. The scene stack is counted
     * and the main looper is never run: the fragment transactions stay
     * queued, so no scene is created (each would need its own data fakes).
     */
    private fun startsAScene(intent: Intent): Boolean {
        prepareMainActivityHost(context)
        installActiveServer("http://127.0.0.1:1")
        val controller = Robolectric.buildActivity(MainActivity::class.java).create()
        assertEquals("the main list is the launch scene", 1, controller.get().sceneCount)

        controller.newIntent(intent)

        return when (val scenes = controller.get().sceneCount) {
            1 -> false
            2 -> true
            else -> throw AssertionError("unexpected scene count $scenes")
        }
    }

    private fun Intent.naming(scene: Class<*>): Intent =
        setAction(StageActivity.ACTION_START_SCENE).putExtra(StageActivity.KEY_SCENE_NAME, scene.name)

    @Test
    fun `MainActivity opens only the allow list for an intent sent to its exported name`() {
        val exported = { Intent(context, MainActivity::class.java) }

        assertFalse(startsAScene(exported().naming(HistoryScene::class.java)))
        assertTrue(startsAScene(exported().naming(DownloadsScene::class.java)))
    }

    @Test
    fun `MainActivity opens any registered scene for an intent sent to the internal alias`() {
        assertTrue(startsAScene(MainActivity.internalSceneIntent(context).naming(HistoryScene::class.java)))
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
