package com.lanraragi.reader.ui.reader

/**
 * The page a jump (chapter list, page slider, stamp list) left from, offered
 * back until the reader turns a page.
 *
 * @property page0 the reader's 0-indexed page, global in a tank session (as
 *   [com.lanraragi.reader.domain.ReaderChapter.page0])
 * @property fraction the intra-page scroll position, as reading progress
 *   stores it: vertical mode only, else 0
 * @property landed the first page reported after the jump, or [NOT_LANDED]
 *   until that report arrives
 */
data class ReaderReturnPoint(
    val page0: Int,
    val fraction: Float,
    val landed: Int = NOT_LANDED,
) {
    companion object {
        const val NOT_LANDED = -1
    }
}

/**
 * When a jump offers its way back and when that offer ends. One value, no
 * modes: each jump replaces the point, the page report that lands the jump
 * fills in [ReaderReturnPoint.landed], and the next page change drops it.
 */
object ReturnPointRules {

    /**
     * A jump to [target] while [first]..[last] is on screen (a two-page spread,
     * else one page) at scroll [fraction]. A target already on screen is no
     * jump and keeps [point].
     */
    fun afterJump(point: ReaderReturnPoint?, first: Int, last: Int, fraction: Float, target: Int): ReaderReturnPoint? =
        if (first < 0 || target in first..maxOf(first, last)) point else ReaderReturnPoint(first, fraction)

    /**
     * The reader reported [first] as its current page out of [size]. The
     * first report after a jump lands it; any later change is a page turn.
     */
    fun afterPagesShown(point: ReaderReturnPoint?, first: Int, size: Int): ReaderReturnPoint? = when {
        // A transient layout with no page on screen says nothing.
        point == null || first < 0 -> point
        size > 0 && point.page0 >= size -> null
        point.landed == ReaderReturnPoint.NOT_LANDED -> if (first == point.page0) null else point.copy(landed = first)
        first == point.landed -> point
        else -> null
    }
}
