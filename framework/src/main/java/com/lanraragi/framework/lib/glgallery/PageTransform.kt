/*
 * Additive framework type for the stamp overlay (see ReaderStampsController).
 */

package com.lanraragi.framework.lib.glgallery

import android.graphics.RectF

/**
 * Immutable snapshot of where one page's image currently sits on screen
 * (GalleryView-local coordinates, zoom/pan applied). Published on the render
 * thread by GalleryView and read on the main thread via
 * [GalleryView.getPageTransforms].
 */
class PageTransform(
    /** 0-indexed reader page. */
    @JvmField val index: Int,
    /**
     * GalleryView-local rect of the whole page's image. For one half of a
     * split wide page it reaches past the screen to where the page's other
     * half would be. Never mutated after publish.
     */
    @JvmField val imageRect: RectF,
    /**
     * The part of [imageRect] this view draws, for one half of a split wide
     * page; null when the whole page is drawn. Anything placed on the page
     * outside it belongs to the other half, which may be attached too.
     */
    @JvmField val clip: RectF? = null,
    /**
     * Degrees clockwise the page is shown turned ([PageRotation]):
     * [imageRect] is the turned page, so a point of the page as stored maps
     * into it through this turn.
     */
    @JvmField val rotation: Int = PageRotation.ROTATION_0,
) {

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PageTransform) return false
        // RectF.equals directly, as Java did (no Intrinsics.areEqual step).
        val clip = this.clip
        val otherClip = other.clip
        val sameClip = if (clip == null) otherClip == null else clip.equals(otherClip)
        return index == other.index && imageRect.equals(other.imageRect) && sameClip && rotation == other.rotation
    }

    override fun hashCode(): Int =
        31 * (31 * (31 * index + imageRect.hashCode()) + (clip?.hashCode() ?: 0)) + rotation
}
