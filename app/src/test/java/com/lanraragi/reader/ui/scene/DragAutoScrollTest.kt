package com.lanraragi.reader.ui.scene

import org.junit.Assert.assertEquals
import org.junit.Test

/** The edge auto-scroll curve (spec 2026-12-03-drag-select-in-mode §3.4). */
class DragAutoScrollTest {

    // A visible band 100..900 with 100 px zones and a 1000 px/s top speed.
    private fun speed(y: Float) = DragAutoScroll.speed(y, top = 100f, bottom = 900f, zone = 100f, maxSpeed = 1000f)

    @Test
    fun `nothing scrolls between the zones or at their inner edges`() {
        assertEquals(0f, speed(500f), 0f)
        assertEquals(0f, speed(200f), 0f)
        assertEquals(0f, speed(800f), 0f)
    }

    @Test
    fun `speed grows with the square of the depth into a zone`() {
        assertEquals(-250f, speed(150f), 0.01f)
        assertEquals(250f, speed(850f), 0.01f)
        assertEquals(-1000f, speed(100f), 0.01f)
        assertEquals(1000f, speed(900f), 0.01f)
    }

    @Test
    fun `beyond the visible edge it is full speed`() {
        assertEquals(-1000f, speed(20f), 0f)
        assertEquals(1000f, speed(990f), 0f)
    }

    @Test
    fun `the zone is a share of the band, at least the minimum, at most half`() {
        assertEquals(120f, DragAutoScroll.zone(1000f, minZone = 48f), 0.01f)
        assertEquals(48f, DragAutoScroll.zone(200f, minZone = 48f), 0.01f)
        assertEquals(30f, DragAutoScroll.zone(60f, minZone = 48f), 0.01f)
        assertEquals(0f, DragAutoScroll.speed(10f, 0f, 0f, zone = 0f, maxSpeed = 1000f), 0f)
    }
}
