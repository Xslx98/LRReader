package com.lanraragi.framework.scene

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/**
 * The stage's stack of scenes: leaving a scene shows the one under it, and
 * the stack comes back in the same order when the activity is recreated
 * (MainActivity is, on every rotation), so back still walks it scene by
 * scene and a scene opened afterwards goes on top.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = StageSceneStackTest.TestApp::class)
class StageSceneStackTest {

    class TestApp : SceneApplication()

    open class TestScene : SceneFragment() {
        /** Every result handed back to this scene: "code/result/value". */
        val results = mutableListOf<String>()

        override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, state: Bundle?): View =
            FrameLayout(inflater.context)

        override fun onSceneResult(requestCode: Int, resultCode: Int, data: Bundle?) {
            results += "$requestCode/$resultCode/${data?.getString(KEY_PICKED)}"
        }
    }

    class ListScene : TestScene()

    class DetailScene : TestScene()

    class CommentsScene : TestScene()

    class TestStage : StageActivity() {
        override fun onStageBeforeCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.AppTheme_Main)
        }

        override val containerViewId: Int get() = STACK_CONTAINER_ID

        override fun getLaunchAnnouncer(): Announcer? = null

        override fun onCreate2(savedInstanceState: Bundle?) {
            setContentView(FrameLayout(this).apply { id = STACK_CONTAINER_ID })
        }
    }

    private lateinit var controller: ActivityController<TestStage>
    private val stage: TestStage get() = controller.get()

    @Before
    fun setUp() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
        for (scene in listOf(ListScene::class.java, DetailScene::class.java, CommentsScene::class.java)) {
            StageActivity.registerLaunchMode(scene, SceneFragment.LAUNCH_MODE_STANDARD)
        }
        SceneFactory.register(ListScene::class.java.name) { ListScene() }
        SceneFactory.register(DetailScene::class.java.name) { DetailScene() }
        SceneFactory.register(CommentsScene::class.java.name) { CommentsScene() }
        controller = Robolectric.buildActivity(TestStage::class.java).setup()
    }

    // The launch modes and factories registered above stay: neither registry
    // has an unregister, and both are keyed by this test's own scene classes.
    @After
    fun tearDown() {
        controller.close()
    }

    private fun start(clazz: Class<out TestScene>) {
        stage.startScene(Announcer(clazz))
        ShadowLooper.idleMainLooper()
    }

    /** The one scene on screen (attached, with its view), which must be the top of the stack. */
    private fun shownScene(): TestScene {
        val shown = stage.supportFragmentManager.fragments.filterIsInstance<TestScene>()
            .filter { !it.isDetached }
        assertEquals("one scene on screen", 1, shown.size)
        assertNotNull("the scene on screen has its view", shown[0].view)
        assertEquals("the scene on screen is the top one", stage.topSceneClass, shown[0].javaClass)
        return shown[0]
    }

    private fun leaveShownScene() {
        shownScene().finish()
        ShadowLooper.idleMainLooper()
    }

    /** Every scene the fragment manager holds, in the order they were opened (tags only grow). */
    private fun scenesByTag(): List<Class<*>> =
        (0 until MAX_TAG).mapNotNull { stage.findSceneByTag(it.toString())?.javaClass }

    @Test
    fun `leaving the top scene shows the one under it, down to the first`() {
        start(ListScene::class.java)
        start(DetailScene::class.java)
        start(CommentsScene::class.java)
        assertEquals(CommentsScene::class.java, shownScene().javaClass)

        leaveShownScene()
        assertEquals(2, stage.sceneCount)
        assertEquals(DetailScene::class.java, shownScene().javaClass)

        leaveShownScene()
        assertEquals(1, stage.sceneCount)
        assertEquals(ListScene::class.java, shownScene().javaClass)
        assertEquals("the scenes left are gone", listOf<Class<*>>(ListScene::class.java), scenesByTag())
        assertFalse(stage.isFinishing)
    }

    @Test
    fun `leaving the only scene closes the stage`() {
        start(ListScene::class.java)

        leaveShownScene()

        assertTrue(stage.isFinishing)
    }

    @Test
    fun `closing a scene under the top one keeps the top one on screen`() {
        start(ListScene::class.java)
        start(DetailScene::class.java)
        start(CommentsScene::class.java)

        stage.finishScene(stage.findSceneByTag("1")!!)
        ShadowLooper.idleMainLooper()

        assertEquals(CommentsScene::class.java, shownScene().javaClass)
        assertEquals(listOf(ListScene::class.java, CommentsScene::class.java), scenesByTag())

        leaveShownScene()
        assertEquals(ListScene::class.java, shownScene().javaClass)
    }

    @Test
    fun `a recreated stage has the same scenes in the same order`() {
        start(ListScene::class.java)
        start(DetailScene::class.java)
        start(CommentsScene::class.java)
        val before = stage

        controller.recreate()
        ShadowLooper.idleMainLooper()

        assertTrue("a new activity", stage !== before)
        assertEquals(3, stage.sceneCount)
        assertEquals(CommentsScene::class.java, shownScene().javaClass)

        leaveShownScene()
        assertEquals(DetailScene::class.java, shownScene().javaClass)
        leaveShownScene()
        assertEquals(ListScene::class.java, shownScene().javaClass)
        assertEquals(1, stage.sceneCount)
    }

    @Test
    fun `a scene opened for a result hands it to the scene that asked, once`() {
        start(ListScene::class.java)
        val list = shownScene()
        stage.startScene(Announcer(DetailScene::class.java).setRequestCode(list, REQUEST_PICK))
        ShadowLooper.idleMainLooper()
        assertEquals(emptyList<String>(), list.results)

        val detail = shownScene()
        detail.setResult(SceneFragment.RESULT_OK, Bundle().apply { putString(KEY_PICKED, "page 9") })
        detail.finish()
        ShadowLooper.idleMainLooper()

        assertEquals(listOf("$REQUEST_PICK/${SceneFragment.RESULT_OK}/page 9"), list.results)
        assertEquals(ListScene::class.java, shownScene().javaClass)
    }

    @Test
    fun `a scene left without setting a result reports it as cancelled`() {
        start(ListScene::class.java)
        val list = shownScene()
        stage.startScene(Announcer(DetailScene::class.java).setRequestCode(list, REQUEST_PICK))
        ShadowLooper.idleMainLooper()

        leaveShownScene()

        assertEquals(listOf("$REQUEST_PICK/${SceneFragment.RESULT_CANCELED}/null"), list.results)
    }

    @Test
    fun `a scene nobody asked for a result tells nobody`() {
        start(ListScene::class.java)
        val list = shownScene()
        start(DetailScene::class.java)

        shownScene().setResult(SceneFragment.RESULT_OK, null)
        leaveShownScene()

        assertEquals(emptyList<String>(), list.results)
    }

    /** The next scene tag is saved too: a tag used twice would make two scenes one to the stack. */
    @Test
    fun `a scene opened after recreation goes on top of the restored ones`() {
        start(ListScene::class.java)
        start(DetailScene::class.java)

        controller.recreate()
        ShadowLooper.idleMainLooper()
        start(ListScene::class.java)

        assertEquals(3, stage.sceneCount)
        assertEquals(
            listOf(ListScene::class.java, DetailScene::class.java, ListScene::class.java),
            scenesByTag(),
        )
        leaveShownScene()
        assertEquals(DetailScene::class.java, shownScene().javaClass)
    }
}

private const val STACK_CONTAINER_ID = 0x7f0fbac4
private const val MAX_TAG = 16
private const val REQUEST_PICK = 7
private const val KEY_PICKED = "picked"
