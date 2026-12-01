/*
 * Copyright (C) 2015 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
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
import android.graphics.drawable.Drawable
import androidx.core.graphics.withSave
import android.util.AttributeSet
import android.view.View
import com.lanraragi.reader.R
import com.lanraragi.framework.util.MathUtils
import androidx.core.content.ContextCompat
import java.text.NumberFormat

/**
 * 5 stars, from 0 to 10
 */
class SimpleRatingView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private val mStarDrawable: Drawable
    private val mStarHalfDrawable: Drawable
    private val mStarOutlineDrawable: Drawable
    private val mRatingSize: Int
    private val mRatingInterval: Int

    private var mRating: Float = 0f
    private var mRatingInt: Int = 0

    init {
        val resources = context.resources
        mStarDrawable = ContextCompat.getDrawable(context, R.drawable.v_star_x16)!!
        mStarHalfDrawable = ContextCompat.getDrawable(context, R.drawable.v_star_half_x16)!!
        mStarOutlineDrawable = ContextCompat.getDrawable(context, R.drawable.v_star_outline_x16)!!
        mRatingSize = resources.getDimensionPixelOffset(R.dimen.rating_size)
        mRatingInterval = resources.getDimensionPixelOffset(R.dimen.rating_interval)

        mStarDrawable.setBounds(0, 0, mRatingSize, mRatingSize)
        mStarHalfDrawable.setBounds(0, 0, mRatingSize, mRatingSize)
        mStarOutlineDrawable.setBounds(0, 0, mRatingSize, mRatingSize)
        contentDescription = describe(mRatingInt)
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(mRatingSize * 5 + mRatingInterval * 4, mRatingSize)
    }

    override fun onDraw(canvas: Canvas) {
        var ratingInt = mRatingInt
        val step = mRatingSize + mRatingInterval
        var numStar = ratingInt / 2
        val numStarHalf = ratingInt % 2
        canvas.withSave {
            while (numStar-- > 0) {
                mStarDrawable.draw(this)
                translate(step.toFloat(), 0f)
            }
            if (numStarHalf == 1) {
                mStarHalfDrawable.draw(this)
                translate(step.toFloat(), 0f)
            }
            var numOutline = 5 - ratingInt / 2 - numStarHalf
            while (numOutline-- > 0) {
                mStarOutlineDrawable.draw(this)
                translate(step.toFloat(), 0f)
            }
        }
    }

    fun setRating(rating: Float) {
        if (mRating != rating) {
            mRating = rating
            val ratingInt = MathUtils.clamp(Math.ceil((rating * 2).toDouble()).toInt(), 0, 10)
            if (mRatingInt != ratingInt) {
                mRatingInt = ratingInt
                contentDescription = describe(ratingInt)
                invalidate()
            }
        }
    }

    fun getRating(): Float = mRating

    /** What the stars show, in words: [halfStars] / 2 out of 5, or "Not rated". */
    private fun describe(halfStars: Int): String {
        if (halfStars == 0) return context.getString(R.string.not_rated)
        val format = NumberFormat.getNumberInstance(resources.configuration.locales[0])
        format.maximumFractionDigits = 1
        return context.getString(R.string.rating_stars_description, format.format(halfStars / 2.0))
    }
}
