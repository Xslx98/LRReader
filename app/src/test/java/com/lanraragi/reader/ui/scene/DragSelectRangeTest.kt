package com.lanraragi.reader.ui.scene

import org.junit.Assert.assertEquals
import org.junit.Test

/** Matrix from spec 2026-09-22-drag-select §6 for the pure range arithmetic. */
class DragSelectRangeTest {

    private val all = { _: Int -> true }

    @Test
    fun `forward drag covers anchor through cursor inclusive`() {
        assertEquals((3..9).toList(), DragSelectRange.range(anchor = 3, cursor = 9, itemCount = 30, canSelect = all))
    }

    @Test
    fun `crossing over the anchor flips the range side and keeps the anchor`() {
        assertEquals((5..8).toList(), DragSelectRange.range(5, 8, 30, all))
        assertEquals((2..5).toList(), DragSelectRange.range(5, 2, 30, all))
        assertEquals(listOf(5), DragSelectRange.range(5, 5, 30, all))
    }

    @Test
    fun `unselectable rows are passed over but never covered`() {
        assertEquals(listOf(1, 2, 5, 6), DragSelectRange.range(1, 6, 30) { it != 3 && it != 4 })
    }

    @Test
    fun `range is clipped to the adapter bounds`() {
        assertEquals((0..2).toList(), DragSelectRange.range(2, -5, 10, all))
        assertEquals((7..9).toList(), DragSelectRange.range(7, 40, 10, all))
        assertEquals(emptyList<Int>(), DragSelectRange.range(1, 5, 0, all))
    }
}
