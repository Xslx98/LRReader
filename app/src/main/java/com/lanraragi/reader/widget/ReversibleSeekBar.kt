/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.lanraragi.reader.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.util.AttributeSet
import android.view.MotionEvent
import androidx.appcompat.widget.AppCompatSeekBar
import com.lanraragi.framework.util.attrColor

class ReversibleSeekBar : AppCompatSeekBar {

    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(context, attrs, defStyleAttr)


    private var mReverse = false

    /**
     * A progress value to mark on the track (the page a jump left from), or -1
     * for none. Drawn over the track like the thumb, so it follows [setReverse].
     */
    var markProgress: Int = -1
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    // A light dot ringed in the accent: it stays visible on the accent-filled
    // part of the track as well as on the empty part.
    private val markFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private val markRing by lazy(LazyThreadSafetyMode.NONE) {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = MARK_RING_DP * resources.displayMetrics.density
            color = context.attrColor(androidx.appcompat.R.attr.colorAccent)
        }
    }

    fun setReverse(reverse: Boolean) {
        mReverse = reverse
        invalidate()
    }

    override fun draw(canvas: Canvas) {
        val reverse = mReverse
        var saveCount = 0
        if (reverse) {
            saveCount = canvas.save()
            val px = this.width / 2.0f
            val py = this.height / 2.0f
            canvas.scale(-1f, 1f, px, py)
        }
        super.draw(canvas)
        drawMark(canvas)
        if (reverse) {
            canvas.restoreToCount(saveCount)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val reverse = mReverse
        var x = 0.0f
        var y = 0.0f
        if (reverse) {
            x = event.x
            y = event.y
            event.setLocation(width - x, y)
        }
        val result = super.onTouchEvent(event)
        if (reverse) {
            event.setLocation(x, y)
        }
        if (event.action == MotionEvent.ACTION_UP) {
            performClick()
        }
        return result
    }

    override fun performClick(): Boolean = super.performClick()

    private fun drawMark(canvas: Canvas) {
        val mark = markProgress
        if (mark < 0 || mark > max || max <= 0) return
        val thumbWidth = thumb?.intrinsicWidth ?: 0
        val x = markCenterX(mark, max, width, paddingLeft, paddingRight, thumbWidth, thumbOffset)
        val radius = MARK_RADIUS_DP * resources.displayMetrics.density
        canvas.drawCircle(x, height / 2f, radius, markFill)
        canvas.drawCircle(x, height / 2f, radius, markRing)
    }

    companion object {
        private const val MARK_RADIUS_DP = 4f
        private const val MARK_RING_DP = 1.5f

        /**
         * Where AbsSeekBar centres its thumb for [progress] out of [max]: the
         * thumb slides over the width between the paddings, widened by twice
         * the thumb offset, with its left edge shifted back by that offset.
         */
        @Suppress("LongParameterList") // the thumb geometry AbsSeekBar uses
        internal fun markCenterX(
            progress: Int,
            max: Int,
            width: Int,
            paddingLeft: Int,
            paddingRight: Int,
            thumbWidth: Int,
            thumbOffset: Int,
        ): Float {
            val available = (width - paddingLeft - paddingRight - thumbWidth + 2 * thumbOffset).coerceAtLeast(0)
            return paddingLeft - thumbOffset + available * progress.toFloat() / max + thumbWidth / 2f
        }
    }
}
