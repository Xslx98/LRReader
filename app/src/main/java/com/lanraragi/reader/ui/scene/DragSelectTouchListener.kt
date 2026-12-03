package com.lanraragi.reader.ui.scene

import com.lanraragi.reader.ui.Haptics
import com.lanraragi.reader.ui.list.SelectionModel
import android.view.Choreographer
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Drag-to-select (spec 2026-09-22-drag-select §4, 2026-12-03-drag-select-in-mode
 * §3): the host's long-press handler calls [startDrag], in or out of the
 * mode. The pressed row (the anchor) flips, and until the finger lifts the
 * drag paints the anchor's new state over every row from the anchor to the
 * finger ([DragSelectRange.paint]): a drag from an unchecked row checks,
 * one from a checked row un-checks, and rows outside the range always show
 * their pre-drag state. Holding the finger in the top or bottom hot zone
 * auto-scrolls the list a little every frame.
 *
 * The drag writes [model] directly, one [SelectionModel.replace] per step,
 * and remembers its anchor and the pre-drag selection by row key ([keyAt]),
 * so a list that re-emits under the drag cannot shift either onto another
 * row. While the finger is down the mode stays on even with zero rows; it
 * ends on lift when nothing is checked ([SelectionModel.exitIfEmpty]).
 *
 * Attached with [RecyclerView.addOnItemTouchListener]. Idle it intercepts
 * nothing, so taps, scrolls and the library's own press handling are
 * untouched; active it takes the rest of the gesture (RecyclerView cancels
 * its own scroll). EasyRecyclerView 0.1.1 runs its press state machine
 * before `super.onTouchEvent`, but after a performed long press it never
 * fires a click, so the drag cannot double as a tap.
 */
class DragSelectTouchListener(
    private val recyclerView: RecyclerView,
    private val model: SelectionModel,
    /** The key of the row at an adapter position, or null past the end. */
    private val keyAt: (position: Int) -> String?,
    /** Rows the drag passes over but never checks (e.g. tank pseudo-rows). */
    private val canSelect: (position: Int) -> Boolean,
) : RecyclerView.OnItemTouchListener {

    private var active = false
    private var anchorKey: String? = null
    /** Where [anchorKey] was last seen; re-resolved when the list moves it. */
    private var anchorPosition = RecyclerView.NO_POSITION
    private var cursor = RecyclerView.NO_POSITION
    private var preDrag: Set<String> = emptySet()
    private var paint = DragSelectRange.Paint.SELECT
    /** A finger is on the list (DOWN seen, UP/CANCEL not yet). */
    private var pointerDown = false
    /** The selection this drag last wrote to [model]. */
    private var written: Set<String> = emptySet()
    private var lastX = 0f
    private var lastY = 0f
    private var scrollStep = 0
    private var scrolling = false

    /** Pull-to-refresh layouts disabled for the drag; re-enabled on end. */
    private val frozenRefreshLayouts = mutableListOf<SwipeRefreshLayout>()

    private val density = recyclerView.resources.displayMetrics.density
    private val choreographer = Choreographer.getInstance()
    private val frameCallback = Choreographer.FrameCallback { onScrollFrame() }

    val isDragging: Boolean get() = active

    /**
     * Called by the host from its long-press handler, in or out of the mode:
     * flips the row at [anchorPosition] (entering the mode with it when it
     * was off) and, while the finger is still down, turns the rest of the
     * gesture into a drag. Without a finger down (an accessibility long
     * click, a long press on a popup) only the row flips.
     *
     * @return false when the row cannot be picked (no key, not selectable)
     */
    fun startDrag(anchorPosition: Int): Boolean {
        val key = keyAt(anchorPosition)
        if (key == null || !canSelect(anchorPosition)) return false
        if (active) endDrag()
        paint = if (model.isSelected(key)) DragSelectRange.Paint.DESELECT else DragSelectRange.Paint.SELECT
        preDrag = model.checked
        written = DragSelectRange.paint(preDrag, listOf(key), paint)
        model.replace(written, stayOn = true)
        anchorKey = key
        this.anchorPosition = anchorPosition
        cursor = anchorPosition
        active = true
        if (pointerDown) holdOffAncestors() else endDrag()
        return true
    }

    /**
     * Keep every ancestor out of the gesture: every ancestor is asked
     * individually, and a pull-to-refresh layout is also disabled for the
     * drag so it can never take the first vertical move as a pull (the
     * seven332 RefreshLayout this was written for ignored the request).
     */
    private fun holdOffAncestors() {
        var parent = recyclerView.parent
        while (parent is ViewGroup) {
            parent.requestDisallowInterceptTouchEvent(true)
            if (parent is SwipeRefreshLayout && parent.isEnabled) {
                parent.isEnabled = false
                frozenRefreshLayouts += parent
            }
            parent = parent.parent
        }
    }

    private fun releaseAncestors() {
        frozenRefreshLayouts.forEach { it.isEnabled = true }
        frozenRefreshLayouts.clear()
        var parent = recyclerView.parent
        while (parent is ViewGroup) {
            parent.requestDisallowInterceptTouchEvent(false)
            parent = parent.parent
        }
    }

    /** Ends an in-flight drag (page reload, view teardown); the selection stays. */
    fun cancel() {
        if (active) endDrag()
    }

    override fun onInterceptTouchEvent(rv: RecyclerView, e: MotionEvent): Boolean {
        trackPointer(e)
        if (!active) return false
        if (e.actionMasked == MotionEvent.ACTION_DOWN) {
            // A new gesture while a drag is still on (its UP never reached
            // the list): let it go.
            endDrag()
            return false
        }
        return true
    }

    override fun onTouchEvent(rv: RecyclerView, e: MotionEvent) {
        trackPointer(e)
        if (!active) return
        when (e.actionMasked) {
            MotionEvent.ACTION_MOVE -> {
                lastX = e.x
                lastY = e.y
                updateCursor()
                updateAutoScroll()
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endDrag()
        }
    }

    private fun trackPointer(e: MotionEvent) {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> pointerDown = true
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> pointerDown = false
        }
    }

    override fun onRequestDisallowInterceptTouchEvent(disallowIntercept: Boolean) = Unit

    // ─── Range ───────────────────────────────────────────────────────────

    private fun updateCursor() {
        val x = lastX.coerceIn(0f, max(0, recyclerView.width - 1).toFloat())
        val y = lastY.coerceIn(0f, max(0, recyclerView.height - 1).toFloat())
        val child = recyclerView.findChildViewUnder(x, y) ?: return
        val position = recyclerView.getChildAdapterPosition(child)
        if (position == RecyclerView.NO_POSITION || position == cursor) return
        cursor = position
        applyRange()
    }

    private fun applyRange() {
        val anchor = resolveAnchor()
        if (anchor == null || !model.isActive) {
            endDrag()
            return
        }
        // A row someone else dropped since the last step (it left the list)
        // stays dropped.
        preDrag = preDrag - (written - model.checked)
        val itemCount = recyclerView.adapter?.itemCount ?: 0
        val covered = DragSelectRange.range(anchor, cursor, itemCount, canSelect).mapNotNull(keyAt)
        val target = DragSelectRange.paint(preDrag, covered, paint)
        if (target == written) return
        written = target
        model.replace(target, stayOn = true)
        Haptics.tick(recyclerView)
    }

    /** The anchor's adapter position now, or null when its row left the list. */
    private fun resolveAnchor(): Int? {
        val key = anchorKey ?: return null
        if (keyAt(anchorPosition) == key) return anchorPosition
        val count = recyclerView.adapter?.itemCount ?: 0
        val found = (0 until count).firstOrNull { keyAt(it) == key } ?: return null
        anchorPosition = found
        return found
    }

    // ─── Edge auto-scroll ────────────────────────────────────────────────

    private fun updateAutoScroll() {
        val height = recyclerView.height
        val zone = max(height * HOT_ZONE_FRACTION, HOT_ZONE_MIN_DP * density)
        val maxStep = MAX_SPEED_DP_PER_FRAME * density
        scrollStep = when {
            lastY < zone -> -(maxStep * (1f - (lastY / zone).coerceIn(0f, 1f))).roundToInt()
            lastY > height - zone -> (maxStep * (1f - ((height - lastY) / zone).coerceIn(0f, 1f))).roundToInt()
            else -> 0
        }
        if (scrollStep != 0 && !scrolling) {
            scrolling = true
            choreographer.postFrameCallback(frameCallback)
        } else if (scrollStep == 0) {
            stopScrolling()
        }
    }

    private fun onScrollFrame() {
        if (!active || scrollStep == 0) {
            scrolling = false
            return
        }
        if (recyclerView.canScrollVertically(if (scrollStep < 0) -1 else 1)) {
            recyclerView.scrollBy(0, scrollStep)
        }
        updateCursor()
        choreographer.postFrameCallback(frameCallback)
    }

    private fun stopScrolling() {
        if (!scrolling) return
        scrolling = false
        scrollStep = 0
        choreographer.removeFrameCallback(frameCallback)
    }

    private fun endDrag() {
        active = false
        stopScrolling()
        anchorKey = null
        anchorPosition = RecyclerView.NO_POSITION
        cursor = RecyclerView.NO_POSITION
        preDrag = emptySet()
        written = emptySet()
        releaseAncestors()
        // A deselect drag may have dropped every row: the mode ends on lift.
        model.exitIfEmpty()
    }

    companion object {
        private const val HOT_ZONE_FRACTION = 0.12f
        private const val HOT_ZONE_MIN_DP = 48f
        private const val MAX_SPEED_DP_PER_FRAME = 24f
    }
}
