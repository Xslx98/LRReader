package com.lanraragi.framework.scene

import android.content.Intent
import android.os.Bundle
import android.widget.FrameLayout
import com.lanraragi.reader.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A stage that decides its launch scene later ([StageActivity.isLaunchDeferred])
 * gets no "unrecognized intent" for the MAIN launch it has not started yet;
 * one that has no launch scene and is not deferring still does.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = StageDeferredLaunchTest.TestApp::class)
class StageDeferredLaunchTest {

    class TestApp : SceneApplication()

    class TestStage : StageActivity() {
        val unrecognized = ArrayList<String?>()

        override val containerViewId: Int get() = CONTAINER_ID

        override fun getLaunchAnnouncer(): Announcer? = null

        override fun isLaunchDeferred(): Boolean = intent.getBooleanExtra(EXTRA_DEFER, false)

        override fun onUnrecognizedIntent(intent: Intent?) {
            unrecognized += intent?.action
        }

        override fun onCreate2(savedInstanceState: Bundle?) {
            setTheme(R.style.AppTheme_Main)
            setContentView(FrameLayout(this).apply { id = CONTAINER_ID })
        }
    }

    private fun launch(defer: Boolean): TestStage =
        Robolectric.buildActivity(
            TestStage::class.java,
            Intent(Intent.ACTION_MAIN).putExtra(EXTRA_DEFER, defer),
        ).setup().get()

    @Test
    fun `a deferred MAIN launch is not an unrecognized intent`() {
        val stage = launch(defer = true)

        assertEquals(emptyList<String?>(), stage.unrecognized)
        assertEquals(0, stage.sceneCount)
    }

    @Test
    fun `a MAIN launch without a scene and without deferring is unrecognized as before`() {
        val stage = launch(defer = false)

        assertEquals(listOf<String?>(Intent.ACTION_MAIN), stage.unrecognized)
    }

    private companion object {
        const val CONTAINER_ID = 0x7f0a7777
        const val EXTRA_DEFER = "defer"
    }
}
