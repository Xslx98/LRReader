package com.lanraragi.reader.widget

import android.widget.ImageView.ScaleType

/**
 * How a cover box ([FixedThumbNew], [TileThumbNew], [FixedThumb]) scales what it
 * shows: a cover fills the box (center-crop); anything else, such as the
 * 48dp failure icon, is shown whole and centred instead of blown up and cut.
 */
internal fun coverScaleType(isTarget: Boolean): ScaleType =
    if (isTarget) ScaleType.CENTER_CROP else ScaleType.CENTER_INSIDE
