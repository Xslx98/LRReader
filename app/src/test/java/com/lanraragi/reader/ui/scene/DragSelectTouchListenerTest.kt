package com.lanraragi.reader.ui.scene

import android.app.Activity
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import java.time.Duration
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.lanraragi.reader.ui.list.SelectionModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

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
    private lateinit var root: FrameLayout
    private val downTime = SystemClock.uptimeMillis()

    @Before
    fun setUp() {
        ShadowChoreographer.setPaused(false)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(FRAME_MS))
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        list = RecyclerView(activity)
        list.layoutManager = LinearLayoutManager(activity)
        list.adapter = rows
        root = FrameLayout(activity).apply { addView(list, 1000, 1000) }
        activity.setContentView(root)
        idle()
        attach(overlay = null)
    }

    private fun attach(overlay: View?) {
        if (::drag.isInitialized) list.removeOnItemTouchListener(drag)
        drag = DragSelectTouchListener(list, model, { rows.keys.getOrNull(it) }, { it !in unselectable }, overlay)
        list.addOnItemTouchListener(drag)
    }

    /**
     * A finger held at [y] (list px) for half a second of frames. From here on
     * frames run only when the test moves the clock: an unpaused Choreographer
     * runs the auto-scroll's self-reposting frame callback on every idle, forever.
     */
    private fun holdAt(y: Float) {
        ShadowChoreographer.setPaused(true)
        val e = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, 500f, y, 0)
        list.dispatchTouchEvent(e)
        e.recycle()
        frames(30)
    }

    /** Runs [count] 60 Hz frames. */
    private fun frames(count: Int) = repeat(count) {
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(FRAME_MS))
    }

    private fun scrolledFromTop() = list.computeVerticalScrollOffset()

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
    fun aLiftWithoutAMove_endsTheDrag() {
        // RecyclerView hands the UP that it intercepts to no onTouchEvent.
        model.replace(checked(3), stayOn = true)
        longPress(3)
        touch(MotionEvent.ACTION_UP, 3)

        assertEquals(false, drag.isDragging)
        assertEquals(false, model.isActive)
    }

    @Test
    fun aLiftWithoutAMove_leavesNoSidewaysStartBehind() {
        model.replace(checked(1), stayOn = true)
        longPress(3)
        touch(MotionEvent.ACTION_UP, 3)

        // A tap far from the old down point: its jitter is no sideways swipe.
        touch(MotionEvent.ACTION_DOWN, 4, x = 100f)
        touch(MotionEvent.ACTION_MOVE, 4, x = 102f)
        touch(MotionEvent.ACTION_UP, 4, x = 102f)
        assertEquals(checked(1, 3), model.checked)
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

    @Test
    fun holdingAtTheBottomEdgeScrollsAndKeepsSelecting() {
        longPress(5)
        moveTo(6)
        holdAt(990f)

        assertTrue(scrolledFromTop() > 0)
        assertTrue("k12" in model.checked)
        val lastShown = list.getChildAdapterPosition(list.findChildViewUnder(500f, 990f)!!)
        assertEquals((5..lastShown).map { "k$it" }.toSet(), model.checked)

        // Leaving the zone stops at once; the rest of the hold scrolls nothing.
        moveTo(5)
        val stopped = scrolledFromTop()
        frames(20)
        assertEquals(stopped, scrolledFromTop())
    }

    @Test
    fun holdingAtTheTopEdgeScrollsBackUp() {
        list.scrollBy(0, 1500)
        idle()
        val start = scrolledFromTop()
        longPress(5)
        moveTo(4)
        holdAt(10f)

        assertTrue(scrolledFromTop() < start)
    }

    @Test
    fun theHotZoneSitsAboveABottomOverlay() {
        // Without an overlay 650 px is mid-list: no scroll.
        longPress(2)
        moveTo(3)
        holdAt(650f)
        assertEquals(0, scrolledFromTop())
        touch(MotionEvent.ACTION_UP, 3)

        val card = View(list.context)
        root.addView(card, FrameLayout.LayoutParams(1000, 300).apply { topMargin = 700 })
        frames(2) // lays the card out (frames are paused since the first hold)
        attach(overlay = card)
        longPress(2)
        moveTo(3)
        holdAt(650f)
        assertTrue(scrolledFromTop() > 0)
    }

    @Test
    fun aFingerOverTheOverlayPicksOnlyRowsAboveIt() {
        val card = View(list.context)
        root.addView(card, FrameLayout.LayoutParams(1000, 300).apply { topMargin = 700 })
        idle()
        attach(overlay = card)
        longPress(2)
        moveTo(3)
        moveTo(9) // under the card

        assertEquals(checked(2, 3, 4, 5, 6), model.checked)
        touch(MotionEvent.ACTION_UP, 9)
    }

    private companion object {
        const val ROW = 100
        const val FRAME_MS = 16L
    }
}
