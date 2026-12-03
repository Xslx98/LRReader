package com.lanraragi.reader.ui.scene

import kotlin.math.max
import kotlin.math.min

/**
 * Pure range arithmetic for drag-to-select (spec 2026-09-22-drag-select §3/§4,
 * 2026-12-03-drag-select-in-mode §4.2).
 *
 * [range] gives the adapter positions a drag covers; the listener turns them
 * into row keys, so the checked set it writes is keyed and a list that
 * changes under the drag cannot move a check onto another row.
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
}
