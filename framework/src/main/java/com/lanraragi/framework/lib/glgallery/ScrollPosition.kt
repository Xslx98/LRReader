package com.lanraragi.framework.lib.glgallery

/**
 * Where vertical reading stands: the first visible [page] and how far down it
 * the viewport's top is, as a [fraction] of the page's height (0 in the pager
 * modes, [GalleryPageView.INVALID_INDEX] with no page on screen).
 *
 * [GalleryView] publishes it from the render thread as one packed value, so a
 * reader on another thread never pairs one frame's page with another frame's
 * fraction, and a frame allocates nothing.
 */
data class ScrollPosition(val page: Int, val fraction: Float) {

    companion object {
        val NONE = ScrollPosition(GalleryPageView.INVALID_INDEX, 0f)

        /** [page] in the high 32 bits, [fraction]'s raw bits in the low 32. */
        internal fun pack(page: Int, fraction: Float): Long =
            (page.toLong() shl Int.SIZE_BITS) or (fraction.toRawBits().toLong() and LOW_BITS)

        internal fun unpack(bits: Long): ScrollPosition =
            ScrollPosition((bits shr Int.SIZE_BITS).toInt(), Float.fromBits(bits.toInt()))

        private const val LOW_BITS = 0xFFFFFFFFL
    }
}
