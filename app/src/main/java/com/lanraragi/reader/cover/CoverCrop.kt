package com.lanraragi.reader.cover

import kotlin.math.roundToInt

/**
 * The geometry of a long-strip cover crop (owner decision 2026-11-29): a
 * card-shaped (2:3, the cover cells' ratio) piece of the original page.
 */
object CoverCrop {

    /** Card height over width (gallery_detail_thumb 128 x 192 dp). */
    const val CARD_ASPECT = 1.5f

    /** A server thumbnail this much taller than wide is a long strip squeezed into its box. */
    const val LONG_ASPECT = 2.5f

    /** A server thumbnail narrower than this (px) is too blurry to show as a cover. */
    const val MIN_THUMB_WIDTH = 120

    /** Whether a server thumbnail of [width] x [height] needs the crop from the original page. */
    fun needsCrop(width: Int, height: Int): Boolean =
        width > 0 && height > 0 && (height > width * LONG_ASPECT || width < MIN_THUMB_WIDTH)

    /**
     * Where the crop starts for a page of [aspect] (height / width) when the
     * reader shows [shownTop]..[shownBottom] of it: the card centred on what
     * is shown, kept inside the page. 0 for a page no taller than a card.
     */
    fun topFraction(shownTop: Float, shownBottom: Float, aspect: Float): Float {
        if (aspect <= CARD_ASPECT) return 0f
        val card = CARD_ASPECT / aspect
        val centre = (shownTop + shownBottom) / 2f
        return (centre - card / 2f).coerceIn(0f, 1f - card)
    }

    /**
     * The rows (top until bottom) of the full-width card-shaped region of a
     * [width] x [height] page starting at [topFraction] of its height, kept
     * inside the page; every row when it is no taller than a card.
     */
    fun rows(width: Int, height: Int, topFraction: Float): IntRange {
        val cardHeight = minOf(height, (width * CARD_ASPECT).roundToInt())
        val top = (topFraction * height).roundToInt().coerceIn(0, height - cardHeight)
        return top until top + cardHeight
    }
}
