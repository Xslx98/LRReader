package com.lanraragi.framework.widget.lockpattern

import android.app.Activity
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Which dots a finger's path enters into the pattern. The app lock compares
 * the result with the saved pattern, so a change here locks out every user
 * whose pattern runs through the dot it changes.
 *
 * Dots are numbered 1..9 row by row, as on a phone keypad.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LockPatternViewGestureTest {

    private class Recorder : LockPatternView.OnPatternListener {
        var detected: List<Int>? = null
        var started = 0
        override fun onPatternStart() {
            started++
        }
        override fun onPatternCleared() = Unit
        override fun onPatternCellAdded(pattern: List<LockPatternView.Cell>) = Unit
        override fun onPatternDetected(pattern: List<LockPatternView.Cell>) {
            detected = pattern.map { it.number }
        }
    }

    private val recorder = Recorder()
    private lateinit var view: LockPatternView

    @Before
    fun setUp() {
        val controller = Robolectric.buildActivity(Activity::class.java)
        val activity = controller.get()
        activity.setTheme(androidx.appcompat.R.style.Theme_AppCompat_Light)
        controller.setup()
        view = LockPatternView(activity, null)
        activity.setContentView(view, ViewGroup.LayoutParams(SIZE, SIZE))
        view.measure(
            View.MeasureSpec.makeMeasureSpec(SIZE, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(SIZE, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, SIZE, SIZE)
        view.onPatternListener = recorder
    }

    private fun touch(action: Int, x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        val event = MotionEvent.obtain(now, now, action, x, y, 0)
        view.onTouchEvent(event)
        event.recycle()
    }

    private fun x(dot: Int) = CELL * ((dot - 1) % 3 + 0.5f)

    private fun y(dot: Int) = CELL * ((dot - 1) / 3 + 0.5f)

    /** The finger goes down on the first dot and jumps from one dot's centre to the next: nothing in between is touched. */
    private fun draw(vararg dots: Int): List<Int>? {
        recorder.detected = null
        touch(MotionEvent.ACTION_DOWN, x(dots.first()), y(dots.first()))
        for (dot in dots.drop(1)) touch(MotionEvent.ACTION_MOVE, x(dot), y(dot))
        touch(MotionEvent.ACTION_UP, x(dots.last()), y(dots.last()))
        return recorder.detected
    }

    @Test
    fun `a line across a row, a column or a diagonal takes the dot it passes over`() {
        assertEquals("along the top row", listOf(1, 2, 3), draw(1, 3))
        assertEquals("back along the bottom row", listOf(9, 8, 7), draw(9, 7))
        assertEquals("down the left column", listOf(1, 4, 7), draw(1, 7))
        assertEquals("up the right column", listOf(9, 6, 3), draw(9, 3))
        assertEquals("down the diagonal", listOf(1, 5, 9), draw(1, 9))
        assertEquals("up the other diagonal", listOf(7, 5, 3), draw(7, 3))
    }

    @Test
    fun `a dot already in the pattern is not taken twice when a line passes over it`() {
        assertEquals(listOf(2, 1, 3), draw(2, 1, 3))
        assertEquals(listOf(5, 1, 9), draw(5, 1, 9))
    }

    @Test
    fun `a knight's move passes over no dot`() {
        assertEquals(listOf(1, 6), draw(1, 6))
        assertEquals(listOf(1, 8), draw(1, 8))
        assertEquals(listOf(9, 2), draw(9, 2))
    }

    @Test
    fun `neighbouring dots are taken as drawn`() {
        assertEquals(listOf(1, 2, 5, 4), draw(1, 2, 5, 4))
    }

    /** Only the middle 60% of a dot's square counts, so a finger between dots enters nothing. */
    @Test
    fun `a touch counts only near a dot's centre`() {
        recorder.detected = null
        // 0.25 of a square from the centre is inside the 0.3 reach, 0.35 is outside it.
        touch(MotionEvent.ACTION_DOWN, x(5) + CELL * 0.25f, y(5) - CELL * 0.25f)
        touch(MotionEvent.ACTION_MOVE, x(6) - CELL * 0.35f, y(6))
        touch(MotionEvent.ACTION_MOVE, x(9), y(9) - CELL * 0.35f)
        touch(MotionEvent.ACTION_MOVE, x(8) + CELL * 0.25f, y(8) + CELL * 0.25f)
        touch(MotionEvent.ACTION_UP, x(8), y(8))

        assertEquals(listOf(5, 8), recorder.detected)
    }

    @Test
    fun `a touch that starts between the dots draws nothing`() {
        recorder.detected = null
        touch(MotionEvent.ACTION_DOWN, CELL.toFloat(), CELL.toFloat())
        touch(MotionEvent.ACTION_UP, CELL.toFloat(), CELL.toFloat())

        assertEquals(null, recorder.detected)
        assertEquals(0, recorder.started)
    }

    private companion object {
        const val SIZE = 900
        const val CELL = SIZE / 3
    }
}
