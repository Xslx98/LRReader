package com.lanraragi.reader.ui.fragment

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R

/**
 * Lays a list out as grouped cards: each run of [groupSizes] adjacent rows
 * sits on one rounded card (the theme's card fill and stroke), with hairline
 * dividers between its rows and a gap between cards. Rows past the last group
 * get no card.
 */
internal class GroupedCardDecoration(
    context: Context,
    private val groupSizes: IntArray,
) : RecyclerView.ItemDecoration() {

    /** Where a row sits in its group, or null outside every group. */
    internal data class Slot(val group: Int, val first: Boolean, val last: Boolean)

    private val density = context.resources.displayMetrics.density
    private val margin = context.resources.getDimensionPixelSize(R.dimen.keyline_margin)
    private val gap = (12 * density).toInt()
    private val radius = 12 * density
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = context.attrColor(R.attr.contentColorPrimary)
    }
    private val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = density
        color = context.attrColor(R.attr.cardStrokeColor)
    }
    private val divider = Paint().apply { color = context.attrColor(R.attr.dividerColor) }
    private val card = RectF()

    internal fun slotOf(position: Int): Slot? {
        if (position < 0) return null
        var start = 0
        groupSizes.forEachIndexed { group, size ->
            if (position < start + size) {
                return Slot(group, position == start, position == start + size - 1)
            }
            start += size
        }
        return null
    }

    override fun getItemOffsets(outRect: Rect, view: View, parent: RecyclerView, state: RecyclerView.State) {
        val slot = slotOf(parent.getChildAdapterPosition(view)) ?: return
        outRect.left = margin
        outRect.right = margin
        if (slot.first) outRect.top = gap
        if (slot.last && slot.group == groupSizes.lastIndex) outRect.bottom = gap
    }

    override fun onDraw(c: Canvas, parent: RecyclerView, state: RecyclerView.State) {
        val rows = (0 until parent.childCount).mapNotNull { i ->
            val child = parent.getChildAt(i)
            slotOf(parent.getChildAdapterPosition(child))?.let { child to it }
        }
        rows.groupBy { it.second.group }.values.forEach { drawCard(c, it) }
        rows.filterNot { it.second.first }.forEach { (child, _) ->
            val y = child.top + child.translationY
            c.drawRect(child.left + margin.toFloat(), y, child.right - margin.toFloat(), y + density, divider)
        }
    }

    /** One card behind the visible [rows] of a group. */
    private fun drawCard(c: Canvas, rows: List<Pair<View, Slot>>) {
        val top = rows.minOf { it.first.top + it.first.translationY }
        val bottom = rows.maxOf { it.first.bottom + it.first.translationY }
        val left = rows.first().first.left.toFloat()
        val right = rows.first().first.right.toFloat()
        // A card cut by the list edge keeps square ends past the edge.
        val openTop = rows.none { it.second.first }
        val openBottom = rows.none { it.second.last }
        card.set(left, if (openTop) top - radius else top, right, if (openBottom) bottom + radius else bottom)
        c.drawRoundRect(card, radius, radius, fill)
        card.inset(stroke.strokeWidth / 2, stroke.strokeWidth / 2)
        c.drawRoundRect(card, radius, radius, stroke)
    }
}
