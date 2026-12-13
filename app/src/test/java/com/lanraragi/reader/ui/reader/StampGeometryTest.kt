package com.lanraragi.reader.ui.reader

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StampGeometryTest {

    @Test
    fun parsePosition_floats() {
        val p = StampGeometry.parsePosition("12.5,34")!!
        assertEquals(12.5f, p.first, 0.0001f)
        assertEquals(34f, p.second, 0.0001f)
    }

    @Test
    fun parsePosition_clampsOutOfRange() {
        val p = StampGeometry.parsePosition("-5,150")!!
        assertEquals(0f, p.first, 0.0001f)
        assertEquals(100f, p.second, 0.0001f)
    }

    @Test
    fun parsePosition_malformed_returnsNull() {
        assertNull(StampGeometry.parsePosition(""))
        assertNull(StampGeometry.parsePosition("12"))
        assertNull(StampGeometry.parsePosition("a,b"))
        assertNull(StampGeometry.parsePosition("1,2,3"))
    }

    @Test
    fun formatPosition_usLocaleTwoDecimals() {
        assertEquals("12.50,34.00", StampGeometry.formatPosition(12.5f, 34f))
        assertEquals("0.00,100.00", StampGeometry.formatPosition(-4f, 130f))
    }

    @Test
    fun roundTrip_formatThenParse() {
        val s = StampGeometry.formatPosition(33.33f, 66.67f)
        val p = StampGeometry.parsePosition(s)!!
        assertEquals(33.33f, p.first, 0.01f)
        assertEquals(66.67f, p.second, 0.01f)
    }

    @Test
    fun normToScreen_maps() {
        // image rect left=100 width=400: norm 25% -> 100 + 0.25*400 = 200
        assertEquals(200f, StampGeometry.normToScreen(25f, 100f, 400f), 0.0001f)
    }

    @Test
    fun screenToNorm_mapsAndClamps() {
        assertEquals(25f, StampGeometry.screenToNorm(200f, 100f, 400f), 0.0001f)
        assertEquals(0f, StampGeometry.screenToNorm(50f, 100f, 400f), 0.0001f)
        assertEquals(100f, StampGeometry.screenToNorm(9999f, 100f, 400f), 0.0001f)
    }

    @Test
    fun screenToNorm_nanRectSize_fallsBack() {
        assertEquals(50f, StampGeometry.screenToNorm(10f, 0f, Float.NaN), 0.0001f)
    }

    @Test
    fun formatPosition_nan_fallsBackToCenter() {
        assertEquals("50.00,34.00", StampGeometry.formatPosition(Float.NaN, 34f))
    }

    @Test
    fun `a stored point turns with the page and comes back unchanged`() {
        // The stored top-left corner, by each clockwise turn.
        assertEquals(0f to 0f, StampGeometry.toShown(0f, 0f, 0))
        assertEquals(100f to 0f, StampGeometry.toShown(0f, 0f, 90))
        assertEquals(100f to 100f, StampGeometry.toShown(0f, 0f, 180))
        assertEquals(0f to 100f, StampGeometry.toShown(0f, 0f, 270))
        // A point near the stored top edge's middle: on the right after a clockwise turn.
        assertEquals(90f to 50f, StampGeometry.toShown(50f, 10f, 90))
        for (rotation in listOf(0, 90, 180, 270)) {
            val (x, y) = StampGeometry.toShown(20f, 70f, rotation)
            assertEquals("turn $rotation", 20f to 70f, StampGeometry.fromShown(x, y, rotation))
        }
    }
}
