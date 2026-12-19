package com.lanraragi.framework.scene

import android.content.Intent
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A `start_scene` intent may come from another app when the stage is
 * exported: [StageActivity] asks [StageActivity.acceptSceneIntent] before it
 * loads the named class (loading runs the class's static initialisers) and
 * starts nothing when the answer is no.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StageActivitySceneIntentTest {

    /**
     * Names of the scene classes whose static initialiser ran. A class is
     * initialised once per class loader, so each test names a class of its
     * own and asks about that one only.
     */
    object Loaded {
        val names: MutableSet<String> = HashSet()
    }

    /** Named only by the refused intent; never referred to in code, so only the stage could load it. */
    class RefusedScene {
        companion object {
            init {
                Loaded.names += "RefusedScene"
            }
        }
    }

    /** Named only by the accepted intent. */
    class AcceptedScene {
        companion object {
            init {
                Loaded.names += "AcceptedScene"
            }
        }
    }

    class Stage : StageActivity() {
        var accept = true
        val asked = ArrayList<String>()
        val loadedWhenAsked = ArrayList<Boolean>()
        val offered = ArrayList<Pair<String, Bundle?>>()
        val unrecognized = ArrayList<Intent?>()

        override val containerViewId: Int = 0
        override fun getLaunchAnnouncer(): Announcer? = null
        override fun onCreate2(savedInstanceState: Bundle?) = Unit

        override fun acceptSceneIntent(intent: Intent, clazzName: String): Boolean {
            asked += clazzName
            loadedWhenAsked += clazzName.substringAfterLast('$') in Loaded.names
            return accept
        }

        /** The last step before the scene is started; null starts nothing. */
        override fun onStartSceneFromIntent(clazz: Class<*>, args: Bundle?): Announcer? {
            offered += clazz.name to args
            return null
        }

        override fun onUnrecognizedIntent(intent: Intent?) {
            unrecognized += intent
        }
    }

    private val controller = Robolectric.buildActivity(Stage::class.java)
    private val stage: Stage = controller.get()

    private fun startSceneIntent(sceneName: String) = Intent(StageActivity.ACTION_START_SCENE)
        .putExtra(StageActivity.KEY_SCENE_NAME, sceneName)
        .putExtra(StageActivity.KEY_SCENE_ARGS, Bundle().apply { putString("k", "v") })

    @Test
    fun `a refused start_scene intent loads no class and starts nothing`() {
        stage.accept = false
        val intent = startSceneIntent("$NESTED\$RefusedScene")

        controller.newIntent(intent)

        assertEquals(listOf("$NESTED\$RefusedScene"), stage.asked)
        assertFalse("the named class must not be loaded for a refused intent", "RefusedScene" in Loaded.names)
        assertEquals(emptyList<Pair<String, Bundle?>>(), stage.offered)
        assertEquals("it is handled like any other intent", listOf<Intent?>(intent), stage.unrecognized)
    }

    @Test
    fun `an accepted start_scene intent is asked about before its class is loaded`() {
        controller.newIntent(startSceneIntent("$NESTED\$AcceptedScene"))

        assertEquals(listOf("$NESTED\$AcceptedScene"), stage.asked)
        assertEquals("the question came before the class was loaded", listOf(false), stage.loadedWhenAsked)
        assertTrue("AcceptedScene" in Loaded.names)
        assertEquals("$NESTED\$AcceptedScene", stage.offered.single().first)
        assertEquals("v", stage.offered.single().second!!.getString("k"))
    }

    private companion object {
        const val NESTED = "com.lanraragi.framework.scene.StageActivitySceneIntentTest"
    }
}
