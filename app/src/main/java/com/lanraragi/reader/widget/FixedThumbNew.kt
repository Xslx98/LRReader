/*
 * Copyright 2019 Hippo Seven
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
import android.graphics.drawable.Drawable
import android.util.AttributeSet

/**
 * The gallery list card's cover. Every loaded cover fills its 2:3 box
 * (center-crop, owner ruling 2026-12-06): a landscape cover no longer sits
 * between letterbox bands, and long strips arrive already top-cropped by
 * CoverCropFetcher. Only the failure icon is shown whole ([coverScaleType]).
 */
class FixedThumbNew @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = 0
) : LoadImageViewNew(context, attrs, defStyle) {

    init {
        placeholder = CoverPlaceholderDrawable(context)
    }

    override fun onPreSetImageDrawable(drawable: Drawable?, isTarget: Boolean) {
        scaleType = coverScaleType(isTarget)
    }

    override fun onPreSetImageResource(resId: Int, isTarget: Boolean) {
        scaleType = coverScaleType(isTarget)
    }
}
