package com.lanraragi.reader.ui.reader

import com.lanraragi.framework.lib.glgallery.ScrollPosition

/**
 * The page a jump (chapter list, page slider, stamp list) left from, offered
 * back until the reader turns a page.
 *
 * @property page0 the reader's 0-indexed page, global in a tank session (as
 *   [com.lanraragi.reader.domain.ReaderChapter.page0])
 * @property fraction the intra-page scroll position, as reading progress
 *   stores it: vertical mode only, else 0
 * @property landed the first page on screen where the jump landed, or
 *   [NOT_LANDED] until the reader reports the landing
 * @property landedLast the last page on screen there (the second page of a
 *   spread, else [landed])
 */
data class ReaderReturnPoint(
    val page0: Int,
    val fraction: Float,
    val landed: Int = NOT_LANDED,
    val landedLast: Int = landed,
) {
    companion object {
        const val NOT_LANDED = -1
    }
}

/**
 * When a jump offers its way back and when that offer ends. One value, no
 * modes: each jump replaces the point, the reader's landing report for that
 * jump fills in where it landed, and the next page turn drops it.
 *
 * A page turn is a report whose pages share none with the pages the point
 * landed on. A report that still shows one of them is the same place laid out
 * again (landscape-only spreads re-pairing on rotation, a pairing shift) and
 * moves the landing with it.
 */
object ReturnPointRules {

    /**
     * A jump to [target] from the reader's latest frame, at [scroll]. A target
     * already on screen is no jump and keeps [point].
     *
     * The page reports ([reportedFirst]..[reportedLast], a two-page spread,
     * else one page) trail the frames, so the frame's page is what is on
     * screen. Its spread is the reported one while the reports still start on
     * that page; once they lag behind, the frame's page alone. With no frame
     * yet ([ScrollPosition.NONE]) the reports are all there is.
     */
    fun afterJump(
        point: ReaderReturnPoint?,
        reportedFirst: Int,
        reportedLast: Int,
        scroll: ScrollPosition,
        target: Int,
    ): ReaderReturnPoint? {
        val first = if (scroll.page >= 0) scroll.page else reportedFirst
        val last = if (first == reportedFirst) maxOf(first, reportedLast) else first
        // The fraction is the frame's own, so it belongs to its page; NONE's is 0.
        return if (first < 0 || target in first..last) point else ReaderReturnPoint(first, scroll.fraction)
    }

    /**
     * The jump that made [point] landed with [first]..[last] on screen out of
     * [size] pages. Landing where it left from (a jump the layout clamped
     * back) offers nothing.
     */
    fun afterLanded(point: ReaderReturnPoint?, first: Int, last: Int, size: Int): ReaderReturnPoint? = when {
        point == null || first < 0 -> point
        size > 0 && point.page0 >= size -> null
        point.page0 in first..maxOf(first, last) -> null
        else -> point.copy(landed = first, landedLast = maxOf(first, last))
    }

    /**
     * The reader reported [first]..[last] on screen out of [size] pages.
     * Before the landing, reports are ignored while [awaitingLanding] (they
     * may predate the jump); a point restored from saved state has no landing
     * report coming and lands on the first one.
     */
    fun afterPagesShown(
        point: ReaderReturnPoint?,
        first: Int,
        last: Int,
        size: Int,
        awaitingLanding: Boolean,
    ): ReaderReturnPoint? {
        val shownLast = maxOf(first, last)
        return when {
            // A transient layout with no page on screen says nothing.
            point == null || first < 0 -> point
            size > 0 && point.page0 >= size -> null
            point.landed == ReaderReturnPoint.NOT_LANDED ->
                if (awaitingLanding) point else afterLanded(point, first, shownLast, size)
            point.page0 in first..shownLast -> null
            first <= point.landedLast && point.landed <= shownLast ->
                point.copy(landed = first, landedLast = shownLast)
            else -> null
        }
    }
}
