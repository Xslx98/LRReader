package com.lanraragi.reader.ui.scene

import android.view.Choreographer
import android.view.View
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.max

/**
 * Scrolls [recyclerView] while a drag's finger holds in a hot zone at the
 * visible top or bottom edge ([DragAutoScroll]). The visible band starts
 * below the list's top padding (the gallery draws under its floating search
 * bar) and ends above its bottom padding or the floating [bottomOverlay]
 * (the batch card), whichever is higher. Steps are time-based, from the
 * Choreographer frame time, so 60 / 90 / 120 Hz screens scroll alike;
 * [onScrolled] runs after every frame so the drag's range keeps growing
 * while the finger holds still.
 */
class DragAutoScroller(
    private val recyclerView: RecyclerView,
    private val bottomOverlay: View?,
    private val onScrolled: () -> Unit,
) {
    private val choreographer = Choreographer.getInstance()
    private val frameCallback = Choreographer.FrameCallback(::onFrame)
    private val density = recyclerView.resources.displayMetrics.density
    private val listLocation = IntArray(2)
    private val overlayLocation = IntArray(2)

    /** px/s, negative = up. */
    private var speed = 0f
    private var running = false
    private var lastFrameNanos = 0L
    /** The sub-pixel part of the steps so far. */
    private var carry = 0f

    /** The top of the visible band (list coordinates): below the top padding. */
    val visibleTop: Float get() = recyclerView.paddingTop.toFloat()

    /** The bottom of the visible band: above the bottom padding or [bottomOverlay]. */
    val visibleBottom: Float
        get() = (recyclerView.height - max(recyclerView.paddingBottom, overlayCover())).toFloat()

    /** The finger is at [y] (list coordinates): start, retune or stop scrolling. */
    fun follow(y: Float) {
        val top = visibleTop
        val bottom = visibleBottom
        val zone = DragAutoScroll.zone(bottom - top, MIN_ZONE_DP * density)
        speed = DragAutoScroll.speed(y, top, bottom, zone, MAX_SPEED_DP_PER_S * density)
        when {
            speed == 0f -> stop()
            !running -> {
                running = true
                lastFrameNanos = 0L
                carry = 0f
                choreographer.postFrameCallback(frameCallback)
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        speed = 0f
        choreographer.removeFrameCallback(frameCallback)
    }

    private fun onFrame(frameTimeNanos: Long) {
        if (!running) return
        val seconds = if (lastFrameNanos == 0L) {
            FIRST_FRAME_S
        } else {
            ((frameTimeNanos - lastFrameNanos) / NANOS_PER_S).coerceIn(0f, MAX_FRAME_S)
        }
        lastFrameNanos = frameTimeNanos
        val step = speed * seconds + carry
        val pixels = step.toInt()
        carry = step - pixels
        if (pixels != 0 && recyclerView.canScrollVertically(pixels)) recyclerView.scrollBy(0, pixels)
        onScrolled()
        choreographer.postFrameCallback(frameCallback)
    }

    /** How many px of the list's bottom [bottomOverlay] covers now (0 when hidden). */
    private fun overlayCover(): Int {
        val overlay = bottomOverlay ?: return 0
        if (overlay.visibility != View.VISIBLE) return 0
        recyclerView.getLocationInWindow(listLocation)
        overlay.getLocationInWindow(overlayLocation)
        // Window locations include the overlay's slide-in translation.
        return (listLocation[1] + recyclerView.height - overlayLocation[1]).coerceIn(0, recyclerView.height)
    }

    private companion object {
        const val MIN_ZONE_DP = 48f
        /** About the old 24 dp per frame at 60 Hz. */
        const val MAX_SPEED_DP_PER_S = 1500f
        const val NANOS_PER_S = 1_000_000_000f
        const val FIRST_FRAME_S = 1f / 60
        /** A stalled frame scrolls at most this long's worth, never a jump. */
        const val MAX_FRAME_S = 0.05f
    }
}
