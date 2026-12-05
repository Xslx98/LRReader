package com.lanraragi.reader.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.PathInterpolator
import androidx.annotation.VisibleForTesting
import androidx.core.graphics.withSave
import androidx.core.view.doOnPreDraw
import kotlin.math.hypot
import kotlin.math.max

/**
 * The old screen, drawn over the recreated activity with a growing hole cut
 * out of it: the new theme shows through a circle that spreads from the
 * tapped dot until the old picture is gone. Swallows touches while it runs,
 * then removes itself and frees the picture.
 */
@SuppressLint("ViewConstructor")
class ThemeRevealOverlay private constructor(
    context: Context,
    private val snapshot: ThemeSwitchTransition.Snapshot,
) : View(context) {

    private val hole = Path()
    private var radius = 0f
    private var animator: ValueAnimator? = null

    init {
        // A picture of the old screen: nothing in it is there any more.
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onDraw(canvas: Canvas) {
        val bitmap = snapshot.bitmap
        if (bitmap.isRecycled) return
        hole.rewind()
        hole.addCircle(snapshot.centerX, snapshot.centerY, radius, Path.Direction.CW)
        canvas.withSave {
            clipOutPath(hole)
            drawBitmap(bitmap, 0f, 0f, null)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = true

    private fun play() {
        val bitmap = snapshot.bitmap
        // A rotation or a resize between the copy and now: the picture no
        // longer lines up, so skip the reveal.
        if (bitmap.width != width || bitmap.height != height) {
            finish()
            return
        }
        animator = ValueAnimator.ofFloat(0f, revealRadius(width, height, snapshot.centerX, snapshot.centerY)).apply {
            duration = DURATION_MS
            interpolator = PathInterpolator(0.4f, 0f, 0.2f, 1f)
            addUpdateListener {
                radius = it.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = finish()
            })
            start()
        }
    }

    private fun finish() {
        (parent as? ViewGroup)?.removeView(this)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        animator?.removeAllListeners()
        animator?.cancel()
        animator = null
        snapshot.bitmap.recycle()
    }

    companion object {
        @VisibleForTesting
        internal const val DURATION_MS = 350L

        /** Distance from the centre to the farthest corner: the circle then covers the view. */
        @VisibleForTesting
        internal fun revealRadius(width: Int, height: Int, centerX: Float, centerY: Float): Float {
            val dx = max(centerX, width - centerX)
            val dy = max(centerY, height - centerY)
            return hypot(dx, dy)
        }

        /**
         * Puts [snapshot] over [activity]'s whole window at once (so the first
         * frame of the new theme never shows uncovered) and starts the reveal
         * just before that frame draws.
         */
        fun show(activity: Activity, snapshot: ThemeSwitchTransition.Snapshot) {
            val decor = activity.window.decorView as? ViewGroup
            if (decor == null) {
                snapshot.bitmap.recycle()
                return
            }
            val overlay = ThemeRevealOverlay(activity, snapshot)
            decor.addView(overlay, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            overlay.doOnPreDraw { overlay.play() }
        }
    }
}
