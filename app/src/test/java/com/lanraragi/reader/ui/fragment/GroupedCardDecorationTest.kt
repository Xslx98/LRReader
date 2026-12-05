package com.lanraragi.reader.ui.fragment

import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The top Settings screen's two grouped cards. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GroupedCardDecorationTest {

    private val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme)
    private val decoration = GroupedCardDecoration(context, intArrayOf(3, 3))

    @Test
    fun rowsFallIntoTheirGroups() {
        val slots = (0..6).map { decoration.slotOf(it) }
        assertEquals(GroupedCardDecoration.Slot(0, first = true, last = false), slots[0])
        assertEquals(GroupedCardDecoration.Slot(0, first = false, last = false), slots[1])
        assertEquals(GroupedCardDecoration.Slot(0, first = false, last = true), slots[2])
        assertEquals(GroupedCardDecoration.Slot(1, first = true, last = false), slots[3])
        assertEquals(GroupedCardDecoration.Slot(1, first = false, last = true), slots[5])
        assertNull("past the last group", slots[6])
        assertNull("no position", decoration.slotOf(RecyclerView.NO_POSITION))
    }

    /** Cards sit inside the keylines, with a gap above each card and below the last one. */
    @Test
    fun offsetsInsetTheCardsAndSeparateThem() {
        val list = RecyclerView(context).apply { layoutManager = LinearLayoutManager(context) }
        list.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = 6
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                object : RecyclerView.ViewHolder(View(parent.context).apply {
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 100)
                }) {}
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
        }
        FrameLayout(context).addView(list, 1000, 2000)
        list.measure(
            View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(2000, View.MeasureSpec.EXACTLY),
        )
        list.layout(0, 0, 1000, 2000)

        val margin = context.resources.getDimensionPixelSize(R.dimen.keyline_margin)
        val offsets = (0 until list.childCount).map { i ->
            Rect().also { decoration.getItemOffsets(it, list.getChildAt(i), list, RecyclerView.State()) }
        }
        offsets.forEach { assertEquals(margin, it.left); assertEquals(margin, it.right) }
        val gap = offsets[0].top
        assertEquals("a gap above the first card", true, gap > 0)
        assertEquals(listOf(gap, 0, 0, gap, 0, 0), offsets.map { it.top })
        assertEquals(listOf(0, 0, 0, 0, 0, gap), offsets.map { it.bottom })
    }
}
