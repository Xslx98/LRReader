package com.lanraragi.reader.ui.scene

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lanraragi.reader.ui.list.SelectionModel
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * A drag driven by real touch events through the RecyclerView: it writes the
 * screen's [SelectionModel] by row key (spec 2026-12-03-drag-select-in-mode).
 * Rows are 100 px tall in a 1000 px list; the finger stays out of the
 * auto-scroll zones.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "w1100dp-h1100dp", application = android.app.Application::class)
class DragSelectTouchListenerTest {

    private class Rows(var keys: List<String>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = keys.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(View(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, ROW)
            }) {}
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
    }

    private val rows = Rows(List(30) { "k$it" })
    private val model = SelectionModel()
    private var unselectable: Set<Int> = emptySet()
    private lateinit var list: RecyclerView
    private lateinit var drag: DragSelectTouchListener
    private val downTime = SystemClock.uptimeMillis()

    @Before
    fun setUp() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        list = RecyclerView(activity)
        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = rows
        activity.setContentView(FrameLayout(activity).apply { addView(list, 1000, 1000) })
        idle()
        drag = DragSelectTouchListener(list, model, { rows.keys.getOrNull(it) }) { it !in unselectable }
        list.addOnItemTouchListener(drag)
    }

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun touch(action: Int, row: Int, x: Float = 500f, dy: Float = 0f) {
        val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, row * ROW + ROW / 2f + dy, 0)
        list.dispatchTouchEvent(e)
        e.recycle()
    }

    /** Finger down on [row], then a flat move sideways: the iOS Photos "Select" start. */
    private fun swipeSideways(row: Int) {
        touch(MotionEvent.ACTION_DOWN, row)
        touch(MotionEvent.ACTION_MOVE, row, x = 600f)
    }

    /** Finger down on [row], held until the host's long press starts the drag. */
    private fun longPress(row: Int) {
        touch(MotionEvent.ACTION_DOWN, row)
        drag.startDrag(row)
    }

    private fun moveTo(row: Int) = touch(MotionEvent.ACTION_MOVE, row)

    private fun checked(vararg keys: Int) = keys.map { "k$it" }.toSet()

    @Test
    fun aDragChecksAnchorThroughCursor_andBackSlideDropsOnlyWhatItAdded() {
        model.replace(setOf("k6", "k20"), stayOn = true)
        longPress(2)
        moveTo(3) // the first move is taken over, the next ones are the drag
        moveTo(7)
        assertEquals(checked(6, 20, 2, 3, 4, 5, 7), model.checked)

        moveTo(4)
        assertEquals(checked(6, 20, 2, 3, 4), model.checked)

        moveTo(1)
        touch(MotionEvent.ACTION_UP, 1)
        assertEquals(checked(6, 20, 2, 1), model.checked)
    }

    @Test
    fun eachStepIsOneChange() {
        var changes = 0
        longPress(1)
        model.onChanged = { changes++ }
        moveTo(2)
        moveTo(8)
        moveTo(8)

        assertEquals(checked(1, 2, 3, 4, 5, 6, 7, 8), model.checked)
        assertEquals(1, changes)
    }

    @Test
    fun unselectableRowsArePassedOver() {
        unselectable = setOf(3, 4)
        longPress(1)
        moveTo(2)
        moveTo(6)

        assertEquals(checked(1, 2, 5, 6), model.checked)
    }

    @Test
    fun aRowInsertedAboveTheAnchor_doesNotMoveTheSelection() {
        longPress(3)
        moveTo(4)
        moveTo(5)

        rows.keys = listOf("new") + rows.keys
        rows.notifyItemInserted(0)
        idle()
        moveTo(7)

        // Positions moved by one; the range still runs from k3 to the row under the finger.
        val underFinger = list.getChildAdapterPosition(list.findChildViewUnder(500f, 7 * ROW + ROW / 2f)!!) - 1
        assertEquals((3..underFinger).map { "k$it" }.toSet(), model.checked)
    }

    @Test
    fun aRowDroppedMidDrag_staysDropped() {
        model.replace(setOf("k9"), stayOn = true)
        longPress(2)
        moveTo(3)
        moveTo(4)

        model.retainAll(rows.keys - "k9")
        moveTo(5)

        assertEquals(checked(2, 3, 4, 5), model.checked)
    }

    @Test
    fun theDragEndsWhenItsAnchorLeavesTheList() {
        longPress(2)
        moveTo(3)
        moveTo(4)

        rows.keys = rows.keys - "k2"
        rows.notifyItemRemoved(2)
        idle()
        moveTo(7)

        assertEquals(checked(2, 3, 4), model.checked)
    }

    @Test
    fun aDragFromACheckedRow_unchecksTheRun_andBackSlideRestoresIt() {
        model.replace(checked(2, 3, 4, 5, 6, 9), stayOn = true)
        longPress(4)
        assertEquals(checked(2, 3, 5, 6, 9), model.checked)

        moveTo(5)
        moveTo(7)
        assertEquals(checked(2, 3, 9), model.checked)

        moveTo(5)
        moveTo(2)
        assertEquals(checked(5, 6, 9), model.checked)

        moveTo(4)
        touch(MotionEvent.ACTION_UP, 4)
        assertEquals(checked(2, 3, 5, 6, 9), model.checked)
    }

    @Test
    fun theModeSurvivesZeroRowsUnderTheFinger_andEndsOnLiftAtZero() {
        model.replace(checked(3, 4), stayOn = true)
        longPress(3)
        moveTo(4)
        moveTo(5)
        assertEquals(emptySet<String>(), model.checked)
        assertEquals(true, model.isActive)

        moveTo(3)
        assertEquals(checked(4), model.checked)
        moveTo(5)
        touch(MotionEvent.ACTION_UP, 5)
        assertEquals(false, model.isActive)
    }

    @Test
    fun aLongPressOutsideTheModeEntersIt_andDragsOn() {
        longPress(5)
        moveTo(6)
        moveTo(7)
        touch(MotionEvent.ACTION_UP, 7)

        assertEquals(checked(5, 6, 7), model.checked)
    }

    @Test
    fun withoutAFingerDown_onlyTheRowFlips() {
        drag.startDrag(2)
        touch(MotionEvent.ACTION_DOWN, 5)
        moveTo(6)
        moveTo(8)

        assertEquals(checked(2), model.checked)
    }

    @Test
    fun anUnselectableRowStartsNothing() {
        unselectable = setOf(2)
        touch(MotionEvent.ACTION_DOWN, 2)

        assertEquals(false, drag.startDrag(2))
        assertEquals(false, model.isActive)
    }

    @Test
    fun inTheMode_aSidewaysSwipeStartsADrag() {
        model.replace(checked(9), stayOn = true)
        swipeSideways(2)
        assertEquals(checked(9, 2), model.checked)

        moveTo(5)
        touch(MotionEvent.ACTION_UP, 5)
        assertEquals(checked(9, 2, 3, 4, 5), model.checked)
    }

    @Test
    fun aSidewaysSwipeFromACheckedRowDeselects() {
        model.replace(checked(2, 3, 4), stayOn = true)
        swipeSideways(2)
        moveTo(3)
        touch(MotionEvent.ACTION_UP, 3)

        assertEquals(checked(4), model.checked)
    }

    @Test
    fun aMostlyVerticalStartStaysAScroll() {
        model.replace(checked(9), stayOn = true)
        touch(MotionEvent.ACTION_DOWN, 2)
        touch(MotionEvent.ACTION_MOVE, 2, x = 510f, dy = 40f)
        touch(MotionEvent.ACTION_MOVE, 2, x = 700f, dy = 40f)
        touch(MotionEvent.ACTION_UP, 2, x = 700f, dy = 40f)

        assertEquals(checked(9), model.checked)
    }

    @Test
    fun outsideTheMode_aSidewaysSwipeDoesNothing() {
        swipeSideways(2)
        moveTo(5)
        touch(MotionEvent.ACTION_UP, 5)

        assertEquals(false, model.isActive)
    }

    @Test
    fun aSidewaysSwipeOnAnUnselectableRowDoesNothing() {
        model.replace(checked(9), stayOn = true)
        unselectable = setOf(2)
        swipeSideways(2)
        moveTo(5)

        assertEquals(checked(9), model.checked)
    }

    private companion object {
        const val ROW = 100
    }
}
