package com.lanraragi.framework.scene

import android.content.Intent
import android.os.Bundle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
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

    /** Set by [NamedScene]'s static initialiser: the class was loaded. */
    object LoadProbe {
        @JvmField var loaded = false
    }

    /** Stands for whatever class the intent names; only ever referred to by name here. */
    class NamedScene {
        companion object {
            init {
                LoadProbe.loaded = true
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
            loadedWhenAsked += LoadProbe.loaded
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

    private fun startSceneIntent() = Intent(StageActivity.ACTION_START_SCENE)
        .putExtra(StageActivity.KEY_SCENE_NAME, NAMED_SCENE)
        .putExtra(StageActivity.KEY_SCENE_ARGS, Bundle().apply { putString("k", "v") })

    @Before
    fun setUp() {
        LoadProbe.loaded = false
    }

    @Test
    fun `a refused start_scene intent loads no class and starts nothing`() {
        stage.accept = false
        val intent = startSceneIntent()

        controller.newIntent(intent)

        assertEquals(listOf(NAMED_SCENE), stage.asked)
        assertFalse("the named class must not be loaded for a refused intent", LoadProbe.loaded)
        assertEquals(emptyList<Pair<String, Bundle?>>(), stage.offered)
        assertEquals("it is handled like any other intent", listOf<Intent?>(intent), stage.unrecognized)
    }

    @Test
    fun `an accepted start_scene intent is asked about before its class is loaded`() {
        controller.newIntent(startSceneIntent())

        assertEquals(listOf(NAMED_SCENE), stage.asked)
        assertEquals("the question came before the class was loaded", listOf(false), stage.loadedWhenAsked)
        assertTrue(LoadProbe.loaded)
        assertEquals(NAMED_SCENE, stage.offered.single().first)
        assertEquals("v", stage.offered.single().second!!.getString("k"))
    }

    private companion object {
        const val NAMED_SCENE = "com.lanraragi.framework.scene.StageActivitySceneIntentTest\$NamedScene"
    }
}
