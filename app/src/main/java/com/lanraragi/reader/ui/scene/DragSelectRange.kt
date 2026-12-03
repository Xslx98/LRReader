package com.lanraragi.reader.ui.scene

import kotlin.math.max
import kotlin.math.min

/**
 * Pure range arithmetic for drag-to-select (spec 2026-09-22-drag-select §3/§4,
 * 2026-12-03-drag-select-in-mode §4.2).
 *
 * [range] gives the adapter positions a drag covers; the listener turns them
 * into row keys and [paint]s them over the pre-drag selection, so the
 * checked set it writes is keyed and a list that changes under the drag
 * cannot move a check onto another row.
 */
object DragSelectRange {

    /**
     * @param anchor adapter position the drag started on
     * @param cursor adapter position currently under the finger
     * @param itemCount adapter size; positions outside `0 until itemCount` are ignored
     * @param canSelect rows the host refuses to check (e.g. tank pseudo-rows)
     * @return the selectable positions from anchor to cursor, ascending
     */
    fun range(anchor: Int, cursor: Int, itemCount: Int, canSelect: (Int) -> Boolean): List<Int> {
        if (itemCount <= 0) return emptyList()
        val from = max(0, min(anchor, cursor))
        val to = min(itemCount - 1, max(anchor, cursor))
        return (from..to).filter(canSelect)
    }

    /** What a drag does to the rows it covers: the anchor's new state. */
    enum class Paint { SELECT, DESELECT }

    /**
     * The whole selection for one drag step: rows outside the range keep
     * their pre-drag state, rows inside take [paint]. Sliding back toward
     * the anchor therefore restores whatever the rows were before the drag.
     */
    fun <K> paint(preDrag: Set<K>, covered: Collection<K>, paint: Paint): Set<K> = when (paint) {
        Paint.SELECT -> preDrag + covered
        Paint.DESELECT -> preDrag - covered.toSet()
    }
}
