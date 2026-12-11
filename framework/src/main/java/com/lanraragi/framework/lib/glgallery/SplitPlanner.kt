package com.lanraragi.framework.lib.glgallery

import com.lanraragi.framework.lib.image.Image

/**
 * Plans the halves of wide pages read in portrait: a wide page (two pages
 * scanned side by side) is read as two turns, its first half and then its
 * second, each filling the screen. Pure and allocation-free: no GL, no
 * Android, results are [Segment] values (one packed `Long`).
 *
 * Like [SpreadPlanner] it works in reading order only: which half is on the
 * right (right-to-left books) is the slot layout's business.
 *
 * Rules:
 * - A page splits when its aspect is above [threshold], it is not animated
 *   (two textures on one animated image would each advance its frames) and
 *   the reader did not ask to see it whole. A page of unknown aspect is whole.
 * - A landing (open, resume, a jump, rotation) is the page's first half.
 * - A turn forward goes from a first half to the second, otherwise to the
 *   next page's landing; a turn back mirrors it, onto a split page's second
 *   half.
 */
internal class SplitPlanner {

    /** What the planner reads about the pages. Implementations must not allocate. */
    interface Pages {
        /** Page count; 0 or less when empty or not known yet. */
        fun pageCount(): Int

        /** Width / height of page [index], or [SpreadPlanner.UNKNOWN_ASPECT] when not known yet. */
        fun pageAspect(index: Int): Float

        /** True when page [index] is known to be animated. */
        fun isAnimated(index: Int): Boolean

        /** True when the reader asked to see page [index] whole. */
        fun isUnsplit(index: Int): Boolean
    }

    /** A page whose aspect is above this is read as two halves. */
    @JvmField
    var threshold = Image.SPLIT_WIDE_ASPECT

    /** Whether page [index] is wide enough to split, whatever the reader asked for. */
    fun isWide(pages: Pages, index: Int): Boolean = pages.pageAspect(index) > threshold && !pages.isAnimated(index)

    /** Whether page [index] is read as two halves. */
    fun shouldSplit(pages: Pages, index: Int): Boolean = isWide(pages, index) && !pages.isUnsplit(index)

    /** Where the reader lands on page [index]: its first half, or the whole page. */
    fun landing(pages: Pages, index: Int): Segment {
        if (index < 0 || index >= pages.pageCount()) return Segment.NONE
        return Segment.of(index, if (shouldSplit(pages, index)) GalleryView.HALF_FIRST else GalleryView.HALF_WHOLE)
    }

    /** The turn after [segment]; [Segment.NONE] past the end. */
    fun after(pages: Pages, segment: Segment): Segment {
        if (segment.isNone) return Segment.NONE
        if (segment.half == GalleryView.HALF_FIRST) return Segment.of(segment.page, GalleryView.HALF_SECOND)
        return landing(pages, segment.page + 1)
    }

    /** The turn before [segment]; [Segment.NONE] before the first page. */
    fun before(pages: Pages, segment: Segment): Segment {
        if (segment.isNone) return Segment.NONE
        if (segment.half == GalleryView.HALF_SECOND) return Segment.of(segment.page, GalleryView.HALF_FIRST)
        val page = segment.page - 1
        if (page < 0 || page >= pages.pageCount()) return Segment.NONE
        return Segment.of(page, if (shouldSplit(pages, page)) GalleryView.HALF_SECOND else GalleryView.HALF_WHOLE)
    }
}

/**
 * One turn of split reading: page [page], shown whole or as one of its two
 * halves in reading order ([GalleryView.HALF_WHOLE], [GalleryView.HALF_FIRST],
 * [GalleryView.HALF_SECOND]). Packed into one `Long`, so returning it never
 * allocates.
 */
@JvmInline
internal value class Segment private constructor(private val packed: Long) {

    val page: Int
        get() = (packed shr 32).toInt()

    val half: Int
        get() = packed.toInt()

    val isNone: Boolean
        get() = page < 0

    override fun toString(): String = when {
        isNone -> "none"
        half == GalleryView.HALF_FIRST -> "$page.1"
        half == GalleryView.HALF_SECOND -> "$page.2"
        else -> "$page"
    }

    companion object {
        /** No segment: out of range, or nothing before the first page. */
        val NONE = Segment(-1L shl 32)

        fun of(page: Int, half: Int): Segment = Segment((page.toLong() shl 32) or (half.toLong() and 0xFFFFFFFFL))
    }
}
