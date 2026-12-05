package com.lanraragi.framework.widget.lockpattern

import android.app.Activity
import android.content.Context
import android.graphics.Rect
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.AudioDeviceInfoBuilder

/**
 * TalkBack on the lock pattern: the nine dots are nodes to explore, and
 * drawing is announced. Dot numbers spell out the pattern, so they are only
 * spoken into headphones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LockPatternViewAccessibilityTest {

    private lateinit var activity: Activity
    private lateinit var view: LockPatternView

    @Before
    fun setUp() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        activity = controller.get()
        activity.setTheme(androidx.appcompat.R.style.Theme_AppCompat_Light)
        controller.setup()
        shadowOf(activity.getSystemService(AccessibilityManager::class.java)).setEnabled(true)
        view = LockPatternView(activity, null)
        activity.setContentView(view, ViewGroup.LayoutParams(SIZE, SIZE))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(SIZE, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(SIZE, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, SIZE, SIZE)
    }

    private fun headphonesOn() {
        val headphones = AudioDeviceInfoBuilder.newBuilder().setType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES).build()
        shadowOf(activity.getSystemService(AudioManager::class.java)).setOutputDevices(listOf(headphones))
    }

    private fun touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        view.onTouchEvent(event)
        event.recycle()
    }

    private fun hover(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        view.dispatchGenericMotionEvent(event)
        event.recycle()
    }

    /** Draws dot 1 then dot 2 (the top row's first two). */
    private fun drawTwoDots() {
        touch(MotionEvent.ACTION_DOWN, CELL / 2f, CELL / 2f)
        touch(MotionEvent.ACTION_MOVE, CELL * 1.5f, CELL / 2f)
        touch(MotionEvent.ACTION_UP, CELL * 1.5f, CELL / 2f)
    }

    private fun announcements(): List<String> =
        shadowOf(activity.getSystemService(AccessibilityManager::class.java)).sentAccessibilityEvents
            .filter { it.eventType == AccessibilityEvent.TYPE_ANNOUNCEMENT }
            .map { it.text.joinToString("") }

    private fun dot(number: Int) = view.accessibilityNodeProvider.createAccessibilityNodeInfo(number)!!

    @Test
    fun drawingIsAnnounced_withoutTheDotNumbers() {
        drawTwoDots()

        val spoken = announcements()
        assertEquals(listOf("Pattern started", "Dot added", "Dot added", "Pattern completed"), spoken)
    }

    @Test
    fun withHeadphonesTheDotNumbersAreSpoken() {
        headphonesOn()
        drawTwoDots()

        assertEquals(listOf("Pattern started", "Dot 1 added", "Dot 2 added", "Pattern completed"), announcements())
        assertEquals("Dot 5", dot(5).contentDescription.toString())
    }

    @Test
    fun aWrongPatternIsAnnounced() {
        view.setPattern(LockPatternView.DisplayMode.Wrong, listOf(LockPatternView.Cell.of(0, 0)))

        assertTrue(announcements().contains("Wrong pattern"))
    }

    @Test
    fun drawnByExploreByTouch_theDotIsSpokenOnce() {
        shadowOf(activity.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(true)
        hover(MotionEvent.ACTION_HOVER_ENTER, CELL / 2f, CELL / 2f)
        hover(MotionEvent.ACTION_HOVER_MOVE, CELL * 1.5f, CELL / 2f)
        hover(MotionEvent.ACTION_HOVER_EXIT, CELL * 1.5f, CELL / 2f)

        assertEquals(listOf("Pattern started", "Pattern completed"), announcements())
        val entered = shadowOf(activity.getSystemService(AccessibilityManager::class.java)).sentAccessibilityEvents
            .filter { it.eventType == AccessibilityEvent.TYPE_VIEW_HOVER_ENTER }
            .mapNotNull { it.contentDescription?.toString() } // The grid itself is entered too, unnamed.
        assertEquals(listOf("Dot", "Dot"), entered)
    }

    @Test
    fun drawnDotsAreNotSelected_onTheSpeaker() {
        drawTwoDots()

        assertFalse(dot(1).isSelected)
    }

    @Test
    fun drawnDotsAreNotSelected_inStealthMode() {
        headphonesOn()
        view.isInStealthMode = true
        drawTwoDots()

        assertFalse(dot(1).isSelected)
    }

    @Test
    fun eachDotIsANodeOverItsCell_selectedOnceDrawn() {
        headphonesOn()
        val centre = dot(5)
        assertEquals("Dot 5", centre.contentDescription.toString())
        val bounds = Rect()
        @Suppress("DEPRECATION")
        centre.getBoundsInParent(bounds)
        assertEquals(Rect(CELL, CELL, CELL * 2, CELL * 2), bounds)
        assertFalse(dot(1).isSelected)

        drawTwoDots()

        assertTrue(dot(1).isSelected)
        assertTrue(dot(2).isSelected)
        assertFalse(dot(3).isSelected)
    }

    private companion object {
        const val SIZE = 300
        const val CELL = SIZE / 3
    }
}
