package com.lanraragi.reader.ui

import android.app.Activity
import android.content.ComponentCallbacks2
import android.graphics.Bitmap
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import com.lanraragi.framework.util.MemoryTrim
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The picture carried across a theme recreate: taken at most once, only by
 * the same task and only while fresh, freed on every other path, and the
 * overlay that shows it removes itself and frees it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ThemeSwitchTransitionTest {

    private val taken = mutableListOf<Bitmap>()

    @After
    fun tearDown() {
        ThemeSwitchTransition.take(taskId = -1)
    }

    private fun snapshot(takenAt: Long = 1_000L, taskId: Int = 7): ThemeSwitchTransition.Snapshot {
        val bitmap = Bitmap.createBitmap(10, 20, Bitmap.Config.ARGB_8888).also { taken += it }
        return ThemeSwitchTransition.Snapshot(bitmap, centerX = 5f, centerY = 15f, takenAt = takenAt, taskId = taskId)
    }

    @Test
    fun theSameTaskTakesItOnce() {
        val s = snapshot()
        ThemeSwitchTransition.store(s)
        assertSame(s, ThemeSwitchTransition.take(taskId = 7, now = 1_200L))
        assertNull(ThemeSwitchTransition.take(taskId = 7, now = 1_200L))
        assertFalse(s.bitmap.isRecycled)
    }

    @Test
    fun anotherTaskGetsNothingAndThePictureIsFreed() {
        val s = snapshot()
        ThemeSwitchTransition.store(s)
        assertNull(ThemeSwitchTransition.take(taskId = 8, now = 1_200L))
        assertTrue(s.bitmap.isRecycled)
        assertFalse(ThemeSwitchTransition.hasPending)
    }

    @Test
    fun aStalePictureIsFreed() {
        val s = snapshot(takenAt = 1_000L)
        ThemeSwitchTransition.store(s)
        assertNotNull(
            "still fresh at the limit",
            ThemeSwitchTransition.take(taskId = 7, now = 1_000L + ThemeSwitchTransition.MAX_AGE_MS),
        )
        val late = snapshot(takenAt = 1_000L)
        ThemeSwitchTransition.store(late)
        assertNull(ThemeSwitchTransition.take(taskId = 7, now = 1_001L + ThemeSwitchTransition.MAX_AGE_MS))
        assertTrue(late.bitmap.isRecycled)
    }

    @Test
    fun anUntakenPictureIsDroppedAfterTheMaxAge() {
        val s = snapshot()
        ThemeSwitchTransition.store(s)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofMillis(ThemeSwitchTransition.MAX_AGE_MS))
        assertFalse(ThemeSwitchTransition.hasPending)
        assertTrue(s.bitmap.isRecycled)
    }

    @Test
    fun memoryPressureDropsIt() {
        val s = snapshot()
        ThemeSwitchTransition.store(s)
        MemoryTrim.dispatch(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
        assertFalse(ThemeSwitchTransition.hasPending)
        assertTrue(s.bitmap.isRecycled)
    }

    @Test
    fun aNewerPictureReplacesAndFreesTheOlder() {
        val old = snapshot()
        ThemeSwitchTransition.store(old)
        ThemeSwitchTransition.store(snapshot())
        assertTrue(old.bitmap.isRecycled)
    }

    @Test
    fun withAnimationsOffTheThemeAppliesAtOnceWithoutAPicture() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val dot = View(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(dot, 10, 10) })
        var applied = 0
        ThemeSwitchTransition.start(activity, dot, apply = { applied++ }, animatorsEnabled = false)
        assertEquals(1, applied)
        assertFalse(ThemeSwitchTransition.hasPending)
    }

    @Test
    fun withAnimationsOnTheThemeAppliesOnceEvenIfNoFrameComes() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val dot = View(activity)
        activity.setContentView(FrameLayout(activity).apply { addView(dot, 10, 10) })
        val decor = activity.window.decorView
        decor.measure(
            View.MeasureSpec.makeMeasureSpec(100, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
        )
        decor.layout(0, 0, 100, 200)
        var applied = 0
        ThemeSwitchTransition.start(activity, dot, apply = { applied++ }, animatorsEnabled = true)
        assertEquals("waits for the frame showing the pick", 0, applied)
        // A second tap while waiting is ignored.
        ThemeSwitchTransition.start(activity, dot, apply = { applied += 10 }, animatorsEnabled = true)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
        assertEquals(1, applied)
    }

    @Test
    fun theRevealRadiusReachesTheFarthestCorner() {
        // From the bottom-left area of a 1080x2400 window: the top-right corner is farthest.
        assertEquals(Math.hypot(1080.0 - 200, 2200.0).toFloat(), ThemeRevealOverlay.revealRadius(1080, 2400, 200f, 2200f), 0.01f)
        // From the centre: half the diagonal.
        assertEquals(Math.hypot(50.0, 100.0).toFloat(), ThemeRevealOverlay.revealRadius(100, 200, 50f, 100f), 0.01f)
    }

    @Test
    fun theOverlayRemovesItselfAndFreesThePicture() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val decor = activity.window.decorView as ViewGroup
        val before = decor.childCount
        val s = snapshot()
        ThemeRevealOverlay.show(activity, s)
        assertEquals(before + 1, decor.childCount)
        // The decor is not 10x20, so the picture does not line up: no reveal,
        // the overlay goes at the first draw.
        decor.viewTreeObserver.dispatchOnPreDraw()
        shadowOf(android.os.Looper.getMainLooper()).idle()
        assertEquals(before, decor.childCount)
        assertTrue(s.bitmap.isRecycled)
    }
}
