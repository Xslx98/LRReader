package com.lanraragi.reader.ui.reader

import android.os.Bundle
import android.view.View
import android.widget.TextView
import com.lanraragi.framework.lib.glgallery.ScrollPosition
import com.lanraragi.framework.util.AnimationUtils
import com.lanraragi.reader.R
import com.lanraragi.reader.widget.ReversibleSeekBar

/**
 * The "back to where you jumped from" button: it floats up after a jump and
 * goes with the next page turn ([ReturnPointRules]). It also marks the page on
 * the slider. View code only; [returnTo] does the jump back.
 */
class ReaderReturnController(
    private val button: TextView,
    private val seekBar: ReversibleSeekBar,
    private val memberTitleAt: (Int) -> String?,
    private val returnTo: (ReaderReturnPoint) -> Unit,
) {
    var point: ReaderReturnPoint? = null
        private set

    /** The slider is being dragged: its page bubble shares the button's row. */
    private var tracking = false

    /** Whether the button is shown or showing (a hide may still be running). */
    private var shown = false

    /** The last jump's landing token; the reader reports its landing with it. */
    private var lastToken = 0

    /** The landing of [lastToken] is not reported yet. */
    private var awaitingLanding = false

    init {
        button.setOnClickListener {
            val target = point ?: return@setOnClickListener
            update(null)
            returnTo(target)
        }
    }

    /**
     * A jump to [target] from [reportedFirst]..[reportedLast], the latest frame at [scroll]
     * (see [ReturnPointRules.afterJump]). Returns the token
     * to pass to the reader's jump; its landing report comes back through
     * [onJumpLanded].
     */
    fun onJump(reportedFirst: Int, reportedLast: Int, scroll: ScrollPosition, target: Int): Int {
        update(ReturnPointRules.afterJump(point, reportedFirst, reportedLast, scroll, target))
        lastToken = if (lastToken == Int.MAX_VALUE) 1 else lastToken + 1
        awaitingLanding = true
        return lastToken
    }

    /** The jump that passed [token] landed with [first]..[last] on screen. An older jump's report is stale. */
    fun onJumpLanded(first: Int, last: Int, token: Int, size: Int) {
        if (token != lastToken || !awaitingLanding) return
        awaitingLanding = false
        update(ReturnPointRules.afterLanded(point, first, last, size))
    }

    fun onPageShown(first: Int, last: Int, size: Int) =
        update(ReturnPointRules.afterPagesShown(point, first, last, size, awaitingLanding))

    fun setTracking(tracking: Boolean) {
        this.tracking = tracking
        render(animate = true)
    }

    fun save(outState: Bundle) {
        val p = point ?: return
        outState.putInt(KEY_PAGE, p.page0)
        outState.putFloat(KEY_FRACTION, p.fraction)
        outState.putInt(KEY_LANDED, p.landed)
        outState.putInt(KEY_LANDED_LAST, p.landedLast)
    }

    fun restore(savedInstanceState: Bundle?) {
        val state = savedInstanceState ?: return
        val page0 = state.getInt(KEY_PAGE, -1)
        if (page0 < 0) return
        val landed = state.getInt(KEY_LANDED, ReaderReturnPoint.NOT_LANDED)
        // No landing report survives the process: a point saved before it
        // lands on the first page report after the restore.
        point = ReaderReturnPoint(page0, state.getFloat(KEY_FRACTION), landed, state.getInt(KEY_LANDED_LAST, landed))
        render(animate = false)
    }

    private fun update(next: ReaderReturnPoint?) {
        val old = point
        point = next
        // A landing report changes nothing on screen.
        if (old?.page0 != next?.page0) render(animate = true)
    }

    private fun render(animate: Boolean) {
        val p = point
        seekBar.markProgress = p?.page0 ?: -1
        if (p != null) {
            val page1 = p.page0 + 1
            button.text = page1.toString()
            val member = memberTitleAt(p.page0)
            button.contentDescription = if (member.isNullOrBlank()) {
                button.context.getString(R.string.reader_return_to_page, page1)
            } else {
                button.context.getString(R.string.reader_return_to_member_page, page1, member)
            }
        }
        setShown(p != null && !tracking, animate)
    }

    private fun setShown(show: Boolean, animate: Boolean) {
        if (show == shown) return
        shown = show
        button.animate().cancel()
        if (!animate) {
            button.alpha = 1f
            button.scaleX = 1f
            button.scaleY = 1f
            button.visibility = if (show) View.VISIBLE else View.INVISIBLE
            return
        }
        if (show) {
            // From where a cancelled hide left it, or from hidden.
            if (button.visibility != View.VISIBLE) {
                button.alpha = 0f
                button.scaleX = HIDDEN_SCALE
                button.scaleY = HIDDEN_SCALE
                button.visibility = View.VISIBLE
            }
            button.animate()
                .alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(ANIMATION_DURATION)
                .setInterpolator(AnimationUtils.FAST_SLOW_INTERPOLATOR)
                .start()
        } else {
            button.animate()
                .alpha(0f).scaleX(HIDDEN_SCALE).scaleY(HIDDEN_SCALE)
                .setDuration(ANIMATION_DURATION)
                .setInterpolator(AnimationUtils.SLOW_FAST_INTERPOLATOR)
                // Not run when a show cancels the hide.
                .withEndAction { button.visibility = View.INVISIBLE }
                .start()
        }
    }

    private companion object {
        const val KEY_PAGE = "return_page"
        const val KEY_FRACTION = "return_fraction"
        const val KEY_LANDED = "return_landed"
        const val KEY_LANDED_LAST = "return_landed_last"
        const val HIDDEN_SCALE = 0.8f
        const val ANIMATION_DURATION = 150L
    }
}
