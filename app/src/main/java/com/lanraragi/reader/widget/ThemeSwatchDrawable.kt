package com.lanraragi.reader.widget

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import androidx.annotation.ColorInt

/**
 * One swatch dot of the drawer's theme row: a disc in the theme's own window
 * colour with a thin outline, so a dot stays visible on a background of the
 * same colour (white on Light, grey on Dark, black on Black). When the owning
 * view is checked, an accent ring is drawn around the disc with a gap.
 *
 * Sizes are in pixels; the disc and ring are centred in the bounds, which are
 * the 48dp touch target.
 */
class ThemeSwatchDrawable(
    @ColorInt fill: Int,
    @ColorInt stroke: Int,
    @ColorInt ring: Int,
    private val discRadius: Float,
    private val strokeWidth: Float,
    private val ringGap: Float,
    private val ringWidth: Float,
) : Drawable() {

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = fill
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = stroke
        this.strokeWidth = this@ThemeSwatchDrawable.strokeWidth
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = ring
        this.strokeWidth = ringWidth
    }

    /** Whether the accent ring is drawn; follows `state_checked`. */
    var isChecked: Boolean = false
        private set

    override fun draw(canvas: Canvas) {
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        canvas.drawCircle(cx, cy, discRadius, fillPaint)
        // The outline sits inside the disc edge so the disc keeps its size.
        canvas.drawCircle(cx, cy, discRadius - strokeWidth / 2, strokePaint)
        if (isChecked) {
            canvas.drawCircle(cx, cy, discRadius + ringGap + ringWidth / 2, ringPaint)
        }
    }

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val checked = state.contains(android.R.attr.state_checked)
        if (checked == isChecked) return false
        isChecked = checked
        invalidateSelf()
        return true
    }

    override fun setAlpha(alpha: Int) {
        fillPaint.alpha = alpha
        strokePaint.alpha = alpha
        ringPaint.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        fillPaint.colorFilter = colorFilter
        strokePaint.colorFilter = colorFilter
        ringPaint.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
