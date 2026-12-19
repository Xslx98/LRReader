package com.lanraragi.framework.scene

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * A scene counts from the moment it is started. Its fragment transaction
 * runs a main-looper turn later, and whatever asks about the stack in
 * between (a second start, a gate check) must already see it: otherwise the
 * scene under a new one stays attached, a single-top scene is stacked
 * twice, and a single-task scene is not found again.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = StagePendingSceneTest.TestApp::class)
class StagePendingSceneTest {

    class TestApp : SceneApplication()

    open class ProbeScene : SceneFragment() {
        val newArguments = ArrayList<Bundle>()

        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
            FrameLayout(inflater.context)

        override fun onNewArguments(args: Bundle) {
            check(context != null) { "new arguments delivered to a scene that was never attached" }
            newArguments += args
        }
    }

    class PlainA : ProbeScene()
    class PlainB : ProbeScene()
    class SingleTop : ProbeScene()
    class SingleTask : ProbeScene()

    class TestStage : StageActivity() {
        override fun onStageBeforeCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.AppTheme_Main)
        }

        override val containerViewId: Int get() = CONTAINER_ID
        override fun getLaunchAnnouncer(): Announcer? = null
        override fun onCreate2(savedInstanceState: Bundle?) {
            setContentView(FrameLayout(this).apply { id = CONTAINER_ID })
        }
    }

    private lateinit var stage: TestStage

    @Before
    fun setUp() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
        register(PlainA::class.java, SceneFragment.LAUNCH_MODE_STANDARD) { PlainA() }
        register(PlainB::class.java, SceneFragment.LAUNCH_MODE_STANDARD) { PlainB() }
        register(SingleTop::class.java, SceneFragment.LAUNCH_MODE_SINGLE_TOP) { SingleTop() }
        register(SingleTask::class.java, SceneFragment.LAUNCH_MODE_SINGLE_TASK) { SingleTask() }
        stage = Robolectric.buildActivity(TestStage::class.java).setup().get()
        ShadowLooper.idleMainLooper()
    }

    private fun register(scene: Class<out ProbeScene>, launchMode: Int, create: () -> ProbeScene) {
        StageActivity.registerLaunchMode(scene, launchMode)
        SceneFactory.register(scene.name, create)
    }

    private fun start(scene: Class<out ProbeScene>, args: Bundle? = null) =
        stage.startScene(Announcer(scene).setArgs(args))

    /** Every scene the fragment manager holds, bottom first, with whether it is showing. */
    private fun scenes(): List<Pair<Class<*>, Boolean>> = stage.supportFragmentManager.let { manager ->
        (0 until MAX_TAG).mapNotNull { manager.findFragmentByTag(it.toString()) as? ProbeScene }
            .map { it.javaClass to !it.isDetached }
    }

    private fun args(value: String) = Bundle().apply { putString("k", value) }

    @Test
    fun `the top scene is known as soon as it is started`() {
        start(PlainA::class.java)

        assertEquals(PlainA::class.java, stage.topSceneClass)
    }

    @Test
    fun `the top scene is known as soon as it is started as the only scene`() {
        stage.startSceneFirstly(Announcer(PlainA::class.java))

        assertEquals(PlainA::class.java, stage.topSceneClass)
    }

    @Test
    fun `a scene started over one that is not attached yet replaces it on screen`() {
        start(PlainA::class.java)
        start(PlainB::class.java)
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(PlainA::class.java to false, PlainB::class.java to true), scenes())
    }

    @Test
    fun `a single-top scene started twice in a row is one scene with the later arguments`() {
        start(SingleTop::class.java, args("first"))
        start(SingleTop::class.java, args("second"))
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(SingleTop::class.java to true), scenes())
        assertEquals(1, stage.sceneCount)
        val scene = stage.findSceneByTag("0") as ProbeScene
        assertEquals("second", scene.requireArguments().getString("k"))
        assertEquals("it was never attached with the first arguments", emptyList<Bundle>(), scene.newArguments)
    }

    @Test
    fun `a single-task scene is returned to although nothing above it is attached yet`() {
        start(SingleTask::class.java)
        start(PlainB::class.java)
        start(SingleTask::class.java)
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(SingleTask::class.java to true), scenes())
        assertEquals(1, stage.sceneCount)
    }

    @Test
    fun `a single-task scene under an attached one is returned to and told its new arguments`() {
        start(SingleTask::class.java, args("first"))
        ShadowLooper.idleMainLooper()
        start(PlainB::class.java)
        ShadowLooper.idleMainLooper()
        assertEquals(listOf(SingleTask::class.java to false, PlainB::class.java to true), scenes())

        start(SingleTask::class.java, args("second"))
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(SingleTask::class.java to true), scenes())
        val scene = stage.findSceneByTag("0") as ProbeScene
        // A scene that exists handles new arguments itself; its own arguments stay what it was created with.
        assertEquals(listOf("second"), scene.newArguments.map { it.getString("k") })
        assertEquals("first", scene.requireArguments().getString("k"))
    }

    @Test
    fun `a single-top scene on top is told its new arguments`() {
        start(SingleTop::class.java, args("first"))
        ShadowLooper.idleMainLooper()

        start(SingleTop::class.java, args("second"))
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(SingleTop::class.java to true), scenes())
        val scene = stage.findSceneByTag("0") as ProbeScene
        assertEquals(listOf("second"), scene.newArguments.map { it.getString("k") })
    }

    @Test
    fun `starting a scene as the only one drops a scene that is not attached yet`() {
        start(PlainA::class.java)
        stage.startSceneFirstly(Announcer(PlainB::class.java))
        ShadowLooper.idleMainLooper()

        assertEquals(listOf(PlainB::class.java to true), scenes())
        assertEquals(1, stage.sceneCount)
    }

    private companion object {
        const val CONTAINER_ID = 0x7f0f0001
        const val MAX_TAG = 16
    }
}
