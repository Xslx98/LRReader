package com.lanraragi.reader.ui.scene

import kotlin.math.max
import kotlin.math.min

/**
 * The edge auto-scroll curve of a drag (spec 2026-12-03-drag-select-in-mode
 * §3.4), pure so it is tested on the JVM. Lengths are px, speeds px/s.
 */
object DragAutoScroll {

    /** Hot-zone depth: a share of the visible band, at least [minZone], at most half the band. */
    fun zone(visibleHeight: Float, minZone: Float): Float =
        min(max(visibleHeight * ZONE_FRACTION, minZone), max(0f, visibleHeight / 2))

    /**
     * Signed scroll speed for a finger at [y] over the visible band
     * [top]..[bottom]: zero outside the hot zones, growing with the square of
     * the depth into a zone (fine control near its inner edge), [maxSpeed] at
     * the edge and beyond it (over the search bar or the batch card).
     * Negative scrolls up.
     */
    fun speed(y: Float, top: Float, bottom: Float, zone: Float, maxSpeed: Float): Float {
        if (zone <= 0f) return 0f
        val up = (top + zone - y) / zone
        val down = (y - (bottom - zone)) / zone
        return when {
            up > 0f -> -maxSpeed * ramp(up)
            down > 0f -> maxSpeed * ramp(down)
            else -> 0f
        }
    }

    private fun ramp(depth: Float): Float = min(depth, 1f).let { it * it }

    private const val ZONE_FRACTION = 0.12f
}
