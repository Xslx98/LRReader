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
import android.util.AttributeSet
import android.widget.LinearLayout
import com.lanraragi.reader.widget.drawer.DrawerLayoutChild

/**
 * The left drawer sheet. It runs edge to edge (its header sits under the
 * status bar, whose icons follow the theme) and is a plain rectangle: a
 * single rounded top corner read as a rounded header on a square sheet
 * (owner's hands-on review, 2026-12-06).
 */
class AppNavigationView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : LinearLayout(context, attrs, defStyleAttr), DrawerLayoutChild {

    private var mWindowPaddingBottom = 0

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        // With a wrap_content width, LinearLayout measures match_parent children
        // at the whole panel width, then remeasures them at the final width but
        // keeps their first height. Text that only wraps at the final width (the
        // theme row's caption, large fonts) would be clipped: measure again at
        // the final width so every child gets the height that width needs.
        if (MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.EXACTLY) {
            super.onMeasure(MeasureSpec.makeMeasureSpec(measuredWidth, MeasureSpec.EXACTLY), heightMeasureSpec)
        }
    }

    override fun onGetWindowPadding(top: Int, bottom: Int) {
        mWindowPaddingBottom = bottom
    }

    override fun getAdditionalTopMargin(): Int = 0

    override fun getAdditionalBottomMargin(): Int = mWindowPaddingBottom
}
