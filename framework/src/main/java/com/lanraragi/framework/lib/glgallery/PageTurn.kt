package com.lanraragi.framework.lib.glgallery

import android.graphics.RectF
import com.lanraragi.framework.lib.glview.glrenderer.GLCanvas
import com.lanraragi.framework.lib.glview.image.ImageTexture

/**
 * How [ImageView] draws a page turned by a quarter or half turn
 * ([PageRotation]): the view places the page as turned, this maps what it
 * draws back to the texture and draws it under a translate + rotate. Holds
 * its rects so a frame allocates nothing.
 */
internal class PageTurn {

    /** Degrees clockwise ([PageRotation]); 0 draws the texture as is. */
    var degrees = PageRotation.ROTATION_0
        private set

    // The drawn source rect in texture coordinates, the texture rect the crop
    // allows, and the target rect centred on the origin before the turn.
    private val texSrc = RectF()
    private val texClip = RectF()
    private val target = RectF()

    /** Sets the turn; false when it was already [degrees]. */
    fun set(degrees: Int): Boolean {
        val d = PageRotation.normalize(degrees)
        if (d == this.degrees) return false
        this.degrees = d
        return true
    }

    /**
     * Tells [texture] where the screen is and records what to draw, for a
     * turned page: [src] and [screen] are rects of the page as turned
     * ([screen] is mapped in place), [cropLeft]..[cropRight] its shown
     * columns, [shownHeight] its height, and [dst] where [src] goes.
     */
    @Suppress("LongParameterList")
    fun place(
        texture: ImageTexture,
        src: RectF,
        dst: RectF,
        screen: RectF,
        cropLeft: Int,
        cropRight: Int,
        shownHeight: Int,
    ) {
        val texW = texture.getWidth()
        val texH = texture.getHeight()
        val d = degrees
        PageRotation.toTexture(texSrc, src.left, src.top, src.right, src.bottom, texW, texH, d)
        PageRotation.toTexture(screen, texW, texH, d)
        PageRotation.toTexture(texClip, cropLeft.toFloat(), 0f, cropRight.toFloat(), shownHeight.toFloat(), texW, texH, d)
        texture.setScreenRegion(screen, texClip.left, texClip.top, texClip.right, texClip.bottom)
        val w = dst.width()
        val h = dst.height()
        if (PageRotation.isQuarter(d)) {
            target.set(-h / 2, -w / 2, h / 2, w / 2)
        } else {
            target.set(-w / 2, -h / 2, w / 2, h / 2)
        }
    }

    /** Draws what [place] recorded so it shows at [dst]. */
    fun draw(canvas: GLCanvas, texture: ImageTexture, dst: RectF) {
        // GLView.render calls onRender before its own save(): the turn must
        // not leak into the children.
        canvas.save(GLCanvas.SAVE_FLAG_MATRIX)
        canvas.translate(dst.centerX(), dst.centerY())
        // Positive angles turn clockwise on the y-down canvas.
        canvas.rotate(degrees.toFloat(), 0f, 0f, 1f)
        texture.draw(canvas, texSrc, target)
        canvas.restore()
    }
}
