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
    /**
     * [SPLIT_HALF] when the page is read as two halves (the span is still
     * the whole page's), [SPLIT_UNSPLIT] when it is wide enough to split but
     * shown whole at the reader's request, [SPLIT_NONE] otherwise.
     */
    @JvmField val split: Int = SPLIT_NONE,
    /**
     * Whether the reader may turn the page by a quarter (split in effect and
     * sideways spreads straightened); [rotation] is the turn it is shown at
     * ([PageRotation] degrees).
     */
    @JvmField val canRotate: Boolean = false,
    @JvmField val rotation: Int = PageRotation.ROTATION_0,
) {

    /** True when the whole height of the image is on screen. */
    val isWhole: Boolean get() = top <= 0f && bottom >= 1f

    companion object {

        /** [split]: a page shown as it is. */
        const val SPLIT_NONE = 0

        /** [split]: a wide page read as two halves. */
        const val SPLIT_HALF = 1

        /** [split]: a wide page shown whole at the reader's request. */
        const val SPLIT_UNSPLIT = 2

        /**
         * The shown span of an image drawn from [imageTop] to [imageBottom]
         * ([imageWidth] wide, GalleryView-local) in a view [viewHeight] tall;
         * null when the image is empty or entirely off screen.
         */
        @JvmStatic
        @JvmOverloads
        fun of(
            imageTop: Float,
            imageBottom: Float,
            imageWidth: Float,
            viewHeight: Int,
            split: Int = SPLIT_NONE,
            canRotate: Boolean = false,
            rotation: Int = PageRotation.ROTATION_0,
        ): PageShown? {
            val height = imageBottom - imageTop
            if (height <= 0f || imageWidth <= 0f) return null
            val top = ((0f - imageTop) / height).coerceIn(0f, 1f)
            val bottom = ((viewHeight - imageTop) / height).coerceIn(0f, 1f)
            if (bottom <= top) return null
            return PageShown(top, bottom, height / imageWidth, split, canRotate, rotation)
        }
    }
}
