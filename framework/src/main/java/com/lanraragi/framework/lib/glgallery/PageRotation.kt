package com.lanraragi.framework.lib.glgallery

import android.graphics.RectF

/**
 * A page shown turned by a quarter turn: angles are degrees clockwise on
 * screen, one of [ROTATION_0], [ROTATION_90], [ROTATION_180], [ROTATION_270].
 * The texture stays as decoded; the view lays out, fits and crops the page
 * as it looks after the turn (its "logical" size) and maps what it draws
 * back to texture coordinates here. Pure and allocation-free.
 */
object PageRotation {

    const val ROTATION_0 = 0
    const val ROTATION_90 = 90
    const val ROTATION_180 = 180
    const val ROTATION_270 = 270

    /** [degrees] as one of the four angles (any multiple of 90, negative too); anything else is 0. */
    @JvmStatic
    fun normalize(degrees: Int): Int {
        if (degrees % ROTATION_90 != 0) return ROTATION_0
        return ((degrees % FULL_TURN) + FULL_TURN) % FULL_TURN
    }

    /** Whether a turn of [degrees] swaps the page's width and height. */
    @JvmStatic
    fun isQuarter(degrees: Int): Boolean = degrees == ROTATION_90 || degrees == ROTATION_270

    /** The page's width after a turn of [degrees], for a [width] x [height] texture. */
    @JvmStatic
    fun shownWidth(width: Int, height: Int, degrees: Int): Int = if (isQuarter(degrees)) height else width

    /** The page's height after a turn of [degrees], for a [width] x [height] texture. */
    @JvmStatic
    fun shownHeight(width: Int, height: Int, degrees: Int): Int = if (isQuarter(degrees)) width else height

    /**
     * Writes into [out] the texture rect of a [texW] x [texH] texture that,
     * turned by [degrees], shows as the rect ([left], [top], [right], [bottom])
     * of the turned page. An empty rect stays empty.
     */
    @JvmStatic
    @Suppress("LongParameterList")
    fun toTexture(
        out: RectF,
        left: Float,
        top: Float,
        right: Float,
        bottom: Float,
        texW: Int,
        texH: Int,
        degrees: Int,
    ) {
        if (left >= right || top >= bottom) {
            out.setEmpty()
            return
        }
        when (degrees) {
            // Turned clockwise, texture (u, v) shows at (texH - v, u).
            ROTATION_90 -> out.set(top, texH - right, bottom, texH - left)
            ROTATION_180 -> out.set(texW - right, texH - bottom, texW - left, texH - top)
            // Turned counter-clockwise, texture (u, v) shows at (v, texW - u).
            ROTATION_270 -> out.set(texW - bottom, left, texW - top, right)
            else -> out.set(left, top, right, bottom)
        }
    }

    /** [toTexture] of [rect] in place. */
    @JvmStatic
    fun toTexture(rect: RectF, texW: Int, texH: Int, degrees: Int) {
        toTexture(rect, rect.left, rect.top, rect.right, rect.bottom, texW, texH, degrees)
    }

    private const val FULL_TURN = 360
}
