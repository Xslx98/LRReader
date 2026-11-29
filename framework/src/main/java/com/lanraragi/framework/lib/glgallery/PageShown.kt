package com.lanraragi.framework.lib.glgallery

/**
 * How much of one page's image is on screen, vertically: [top] and [bottom]
 * are fractions (0..1) of the image's height, [aspect] is its height over
 * its width as drawn. Read at a long press so the page menu can act on the
 * part of a long page the reader is looking at.
 */
class PageShown(
    @JvmField val top: Float,
    @JvmField val bottom: Float,
    @JvmField val aspect: Float,
) {

    /** True when the whole height of the image is on screen. */
    val isWhole: Boolean get() = top <= 0f && bottom >= 1f

    companion object {

        /**
         * The shown span of an image drawn from [imageTop] to [imageBottom]
         * ([imageWidth] wide, GalleryView-local) in a view [viewHeight] tall;
         * null when the image is empty or entirely off screen.
         */
        @JvmStatic
        fun of(imageTop: Float, imageBottom: Float, imageWidth: Float, viewHeight: Int): PageShown? {
            val height = imageBottom - imageTop
            if (height <= 0f || imageWidth <= 0f) return null
            val top = ((0f - imageTop) / height).coerceIn(0f, 1f)
            val bottom = ((viewHeight - imageTop) / height).coerceIn(0f, 1f)
            if (bottom <= top) return null
            return PageShown(top, bottom, height / imageWidth)
        }
    }
}
