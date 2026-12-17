package com.lanraragi.framework.widget.recyclerview

import android.app.Activity
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.time.Duration

/**
 * A reload that scrolls back to the top while a row already on screen becomes
 * the first one, because the rows before it went or moved down.
 */
@RunWith(RobolectricTestRunner::class)
@LooperMode(LooperMode.Mode.PAUSED)
@Config(sdk = [28], application = android.app.Application::class)
class AutoStaggeredGridReloadTest {

    /** Rows named by number, 100 px high. */
    private class Rows(val shown: MutableList<Int>) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        override fun getItemCount() = shown.size
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            object : RecyclerView.ViewHolder(View(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(RecyclerView.LayoutParams.MATCH_PARENT, ROW)
            }) {}
        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            holder.itemView.tag = shown[position]
        }

        /** Keeps only [rows], each gone row its own removal (as a diff reports them). */
        fun keepOnly(rows: Set<Int>) {
            for (i in shown.indices.reversed()) {
                if (shown[i] in rows) continue
                shown.removeAt(i)
                notifyItemRemoved(i)
            }
        }

        fun move(from: Int, to: Int) {
            shown.add(to, shown.removeAt(from))
            notifyItemMoved(from, to)
        }
    }

    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
    private val rows = Rows((0 until 50).toMutableList())

    private fun idle(ms: Long = 0) = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))

    /** A 1000 x 1000 px list of [rows] in columns of [columnSize] px. */
    private fun list(columnSize: Int): RecyclerView {
        val list = RecyclerView(activity)
        list.layoutManager = AutoStaggeredGridLayoutManager(columnSize, StaggeredGridLayoutManager.VERTICAL)
        list.adapter = rows
        activity.setContentView(FrameLayout(activity).apply { addView(list, 1000, 1000) })
        idle()
        return list
    }

    private fun RecyclerView.scrollTo(position: Int) =
        (layoutManager as StaggeredGridLayoutManager).scrollToPositionWithOffset(position, 0)

    /** Row number to (left, top), once the animations are over. */
    private fun RecyclerView.settled(): Map<Any, Pair<Int, Int>> {
        idle(2000)
        return (0 until childCount).map(::getChildAt).associate { it.tag to (it.left to it.top) }
    }

    @Test
    fun aRowOnScreenBecomesTheFirst_theListStartsWithIt() {
        val list = list(columnSize = 1000)
        rows.keepOnly(setOf(3, 5))
        list.scrollTo(0)
        assertEquals(mapOf(3 to (0 to 0), 5 to (0 to ROW)), list.settled())
    }

    @Test
    fun aRowOnScreenBecomesTheFirst_inTwoColumns() {
        val list = list(columnSize = 500)
        rows.keepOnly(setOf(3, 5, 6))
        list.scrollTo(0)
        assertEquals(mapOf(3 to (0 to 0), 5 to (500 to 0), 6 to (0 to ROW)), list.settled())
    }

    @Test
    fun aRowOnScreenBecomesTheFirst_fromTheMiddleOfTheList() {
        val list = list(columnSize = 1000)
        list.scrollTo(20)
        idle()
        rows.keepOnly(setOf(22, 24))
        list.scrollTo(0)
        assertEquals(mapOf(22 to (0 to 0), 24 to (0 to ROW)), list.settled())
    }

    @Test
    fun theFirstRowMovesDownOne_theListStartsWithTheNewFirst() {
        val list = list(columnSize = 1000)
        rows.move(0, 1)
        list.scrollTo(0)
        val shown = list.settled()
        assertEquals(listOf(0 to 0, 0 to ROW, 0 to 2 * ROW), listOf(shown[1], shown[0], shown[2]))
    }

    @Test
    fun theFirstRowMovesFarDown_theListStartsWithTheNewFirst() {
        val list = list(columnSize = 1000)
        rows.move(0, 40)
        list.scrollTo(0)
        val shown = list.settled()
        assertEquals(listOf(0 to 0, 0 to ROW, null), listOf(shown[1], shown[2], shown[0]))
    }

    private companion object {
        const val ROW = 100
    }
}
