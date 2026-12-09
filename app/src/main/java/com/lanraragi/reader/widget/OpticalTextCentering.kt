package com.lanraragi.reader.widget

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.text.style.ReplacementSpan
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Optical vertical centring for a single-line [TextView] that sits between
 * icons, such as the search bar's title and its edit field.
 *
 * Gravity centring puts the font's line box (ascent to descent) in the
 * middle, which lands the baseline where capitals look centred: an
 * all-lowercase query ("test") then reads low next to the icons. This
 * centres the band from the baseline to halfway between the x-height and
 * the cap height instead, measured from the real glyphs of the font in use
 * (device fonts such as MiSans differ from Roboto). The result is a fixed
 * pair of paddings, so the text does not move while the user types, and
 * every view styled alike gets the same baseline.
 */
internal object OpticalTextCentering {

    /**
     * Paddings (top, bottom) in px that move the baseline from its line-box
     * centred position to [opticalCenter] px below the box centre. [ascent]
     * is the font's (negative) ascent and [descent] its descent.
     */
    fun paddings(ascent: Float, descent: Float, opticalCenter: Float): Pair<Int, Int> {
        // With the box centred, the baseline sits (-ascent - descent) / 2
        // below the centre.
        val lineBoxBaseline = (-ascent - descent) / 2f
        // Positive: the text has to move up, so pad the bottom twice that
        // (a wrap-content view stays centred in its parent).
        val shift = ((lineBoxBaseline - opticalCenter) * 2f).roundToInt()
        return if (shift >= 0) 0 to shift else -shift to 0
    }

    /** Height above the baseline of the optical centre line. */
    fun opticalCenter(capHeight: Float, xHeight: Float): Float = (capHeight + xHeight) / 4f

    fun opticalCenter(paint: Paint): Float {
        val bounds = Rect()
        paint.getTextBounds("H", 0, 1, bounds)
        val capHeight = -bounds.top.toFloat()
        paint.getTextBounds("x", 0, 1, bounds)
        return opticalCenter(capHeight, -bounds.top.toFloat())
    }

    fun apply(view: TextView) {
        view.includeFontPadding = false
        val metrics = view.paint.fontMetrics
        val (top, bottom) = paddings(metrics.ascent, metrics.descent, opticalCenter(view.paint))
        view.setPaddingRelative(view.paddingStart, top, view.paddingEnd, bottom)
    }
}

/**
 * An inline icon centred on the text's optical centre line. Unlike
 * ImageSpan it never enlarges the line, so a hint that carries an icon
 * keeps the baseline of the text typed in its place.
 */
internal class OpticalCenterImageSpan(private val drawable: Drawable) : ReplacementSpan() {

    override fun getSize(paint: Paint, text: CharSequence?, start: Int, end: Int, fm: Paint.FontMetricsInt?): Int =
        drawable.bounds.right

    override fun draw(
        canvas: Canvas,
        text: CharSequence?,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint
    ) {
        val centerY = y - OpticalTextCentering.opticalCenter(paint)
        canvas.save()
        canvas.translate(x, centerY - drawable.bounds.height() / 2f)
        drawable.draw(canvas)
        canvas.restore()
    }
}
