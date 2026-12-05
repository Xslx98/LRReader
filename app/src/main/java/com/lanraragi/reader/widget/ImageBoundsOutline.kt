package com.lanraragi.reader.widget

import android.graphics.Outline
import android.graphics.RectF
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.ImageView
import kotlin.math.roundToInt

/**
 * Rounds the corners of the image an [ImageView] actually draws, not of the
 * view: a `fitCenter` cover letterboxed inside its slot still gets four round
 * corners. Without a drawable it rounds the whole view. The view must call
 * [View.invalidateOutline] when its drawable or matrix changes.
 */
internal class ImageBoundsOutline(private val radius: Float) : ViewOutlineProvider() {

    private val rect = RectF()

    override fun getOutline(view: View, outline: Outline) {
        val bounds = (view as? ImageView)?.drawable?.bounds
        if (bounds == null || bounds.isEmpty) {
            outline.setRoundRect(0, 0, view.width, view.height, radius)
            return
        }
        rect.set(bounds)
        view.imageMatrix.mapRect(rect)
        rect.offset(view.paddingLeft.toFloat(), view.paddingTop.toFloat())
        if (!rect.intersect(0f, 0f, view.width.toFloat(), view.height.toFloat())) {
            outline.setEmpty()
            return
        }
        outline.setRoundRect(
            rect.left.roundToInt(), rect.top.roundToInt(),
            rect.right.roundToInt(), rect.bottom.roundToInt(), radius,
        )
    }
}
