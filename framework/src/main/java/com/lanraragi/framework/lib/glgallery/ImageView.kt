/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.lanraragi.framework.lib.glgallery

import android.graphics.Rect
import android.graphics.RectF
import com.lanraragi.framework.lib.glview.anim.AlphaAnimation
import com.lanraragi.framework.lib.glview.anim.AnimatorDurationScale
import com.lanraragi.framework.lib.glview.glrenderer.GLCanvas
import com.lanraragi.framework.lib.glview.image.ImageTexture
import com.lanraragi.framework.lib.glview.image.TileRegions
import com.lanraragi.framework.lib.glview.view.GLView
import com.lanraragi.framework.util.AnimationUtils
import com.lanraragi.framework.util.MathUtils
import java.util.Arrays
import kotlin.math.max
import kotlin.math.min

@Suppress("LargeClass") // fit, zoom, pan, crop and turn share one page geometry (dstRect); the turned draw lives in PageTurn
internal class ImageView : GLView(), ImageTexture.Callback, PanTarget {

    var imageTexture: ImageTexture? = null
        set(imageTexture) {
            // Remove callback
            val oldTexture = field
            if (oldTexture != null) {
                oldTexture.callback = null
                oldTexture.stop()
            }

            val oldTextureWidth = textureWidth
            val oldTextureHeight = textureHeight

            field = imageTexture

            if (imageTexture != null) {
                imageTexture.callback = this
                updateShownSize(imageTexture)

                // Start alpha animation, do not show animation for image has no valid rect
                getValidRect(validRect)
                if (!validRect.isEmpty) {
                    // Follows the system animator scale (0 = no fade).
                    alphaAnimation.duration = AnimatorDurationScale.scale(ALPHA_ANIMATION_DURING)
                    startAnimation(alphaAnimation, true)
                    imageTexture.start()
                }
            } else {
                updateShownSize(null)
            }
            spread?.setPage(spreadSide, spreadTextureWidth(), spreadTextureHeight())

            scaleOffsetDirty = true
            positionInRootDirty = true

            if (oldTextureWidth != textureWidth || oldTextureHeight != textureHeight) {
                requestLayout()
            }
        }

    // The width of what this view shows: the page's, or its cropped
    // columns' (cropLeftTexel..cropRightTexel). Layout, fit, zoom and pan all
    // work on it, so a cropped half behaves as an image of its own. All three
    // are the page as shown, after any turn (rotation): a quarter turn swaps
    // the texture's width and height.
    private var textureWidth = 0
    private var textureHeight = 0
    private var fullTextureWidth = 0

    // The turn the page is shown at (PageRotation); the texture stays as
    // decoded and only the draw turns it.
    private val turn = PageTurn()

    /**
     * Shows the page turned by [degrees] clockwise (a multiple of 90). Like
     * [setHorizontalCrop], the page view sets this before it binds a page;
     * the crop applies to the page as turned. Never combined with a spread:
     * pages turn only while split, and split never shows spreads.
     */
    fun setPageRotation(degrees: Int) {
        if (!turn.set(degrees)) {
            return
        }
        val oldWidth = textureWidth
        val oldHeight = textureHeight
        updateShownSize(imageTexture)
        onShownSizeChanged(oldWidth, oldHeight)
    }

    // The crop or the turn changed what is shown: refit, and lay out again
    // when the shown size moved.
    private fun onShownSizeChanged(oldWidth: Int, oldHeight: Int) {
        scaleOffsetDirty = true
        positionInRootDirty = true
        if (oldWidth != textureWidth || oldHeight != textureHeight) {
            requestLayout()
        }
        invalidate()
    }

    /** Degrees clockwise the page is shown turned (see [setPageRotation]). */
    val pageRotation: Int
        get() = turn.degrees

    // The page as shown: the texture's size, swapped by a quarter turn, at
    // least 1 x 1, then the crop.
    private fun updateShownSize(texture: ImageTexture?) {
        if (texture == null) {
            fullTextureWidth = 1
            textureHeight = 1
        } else {
            val w = texture.getWidth()
            val h = texture.getHeight()
            fullTextureWidth = PageRotation.shownWidth(w, h, turn.degrees).coerceAtLeast(1)
            textureHeight = PageRotation.shownHeight(w, h, turn.degrees).coerceAtLeast(1)
        }
        updateCropTexels()
    }

    // Horizontal crop as fractions of the page's width as shown, after any
    // turn (one half of a split wide page); 0..1 shows the whole page. Never
    // combined with a spread.
    private var cropLeft = 0f
    private var cropRight = 1f
    private var cropLeftTexel = 0
    private var cropRightTexel = 0

    /**
     * Shows only the columns of the page as shown (after any turn) between
     * [left] and [right] (fractions of its width, `0..1`); `0, 1` shows all
     * of it. The page view sets this
     * before it binds a page, so the first layout already sees the cropped
     * width.
     */
    fun setHorizontalCrop(left: Float, right: Float) {
        val l = left.coerceIn(0f, 1f)
        val r = right.coerceIn(l, 1f)
        if (l == cropLeft && r == cropRight) {
            return
        }
        cropLeft = l
        cropRight = r
        val oldWidth = textureWidth
        updateCropTexels()
        onShownSizeChanged(oldWidth, textureHeight)
    }

    /** Whether [setHorizontalCrop] narrowed the image. */
    val isCropped: Boolean
        get() = cropLeft > 0f || cropRight < 1f

    /**
     * Widens [rect], where the cropped columns are drawn, to where the whole
     * page as shown (after any turn) would be at the same scale (see [getImageRect]).
     */
    internal fun projectToFullImage(rect: RectF) {
        val shown = textureWidth
        if (shown <= 0) return
        val texel = rect.width() / shown
        rect.left -= cropLeftTexel * texel
        rect.right = rect.left + fullTextureWidth * texel
    }

    private fun updateCropTexels() {
        val full = fullTextureWidth
        cropLeftTexel = (full * cropLeft + 0.5f).toInt().coerceIn(0, full)
        cropRightTexel = (full * cropRight + 0.5f).toInt().coerceIn(cropLeftTexel, full)
        if (cropRightTexel - cropLeftTexel < 1) {
            // A crop narrower than one texel still shows one.
            cropRightTexel = (cropLeftTexel + 1).coerceAtMost(full)
            cropLeftTexel = (cropRightTexel - 1).coerceAtLeast(0)
        }
        textureWidth = (cropRightTexel - cropLeftTexel).coerceAtLeast(1)
    }

    private val dstRect = RectF()
    private val srcActualRect = RectF()
    private val dstActualRect = RectF()
    private val validRect = Rect()
    private val screenInTexture = RectF()
    private val rootPosition = IntArray(2)

    private var scaleMode = SCALE_FIT
    private var startPosition = START_POSITION_TOP_RIGHT
    private var scaleValue = 1.0f

    override var scale = 1.0f
        private set

    // Set while this page is one half of a two-page spread: the viewport then
    // owns dstRect, and the scale mode and start position do not apply.
    private var spread: SpreadViewport? = null
    private var spreadSide = SpreadViewport.LEFT
    private var spreadVersion = 0

    private fun spreadTextureWidth(): Int = if (imageTexture == null) 0 else textureWidth

    private fun spreadTextureHeight(): Int = if (imageTexture == null) 0 else textureHeight

    /** Shows this page on [side] of [viewport]'s spread until [detachSpread]. */
    fun attachSpread(viewport: SpreadViewport, side: Int) {
        spread = viewport
        spreadSide = side
        viewport.setPage(side, spreadTextureWidth(), spreadTextureHeight())
        scaleOffsetDirty = true
        positionInRootDirty = true
    }

    /** Back to a page of its own, laid out by the scale mode. */
    fun detachSpread() {
        if (spread == null) {
            return
        }
        spread = null
        scaleOffsetDirty = true
        positionInRootDirty = true
    }

    private fun applySpread(viewport: SpreadViewport) {
        if (width == 0 || height == 0) {
            scaleOffsetDirty = true
            return
        }
        viewport.layout(width, height)
        viewport.dst(spreadSide, dstRect)
        spreadVersion = viewport.version
        initialScale = scale
        scaleOffsetDirty = false
        positionInRootDirty = true
    }

    private var initialScale = 1f
    internal val zoomed get() = kotlin.math.abs(scale - initialScale) > 0.001f
    private var scaleOffsetDirty = true
    private var positionInRootDirty = true

    private val alphaAnimation: AlphaAnimation = AlphaAnimation(0.0f, 1.0f)

    init {
        alphaAnimation.duration = ALPHA_ANIMATION_DURING
        alphaAnimation.interpolator = AnimationUtils.FAST_SLOW_INTERPOLATOR
    }

    override fun getSuggestedMinimumWidth(): Int =
        max(super.getSuggestedMinimumWidth(), if (imageTexture == null) 0 else textureWidth)

    override fun getSuggestedMinimumHeight(): Int =
        max(super.getSuggestedMinimumHeight(), if (imageTexture == null) 0 else textureHeight)

    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        if (imageTexture == null) {
            super.onMeasure(widthSpec, heightSpec)
            return
        }

        val ratio = textureWidth.toFloat() / textureHeight
        val widthSize = MeasureSpec.getSize(widthSpec)
        val heightSize = MeasureSpec.getSize(heightSpec)
        val widthMode = MeasureSpec.getMode(widthSpec)
        val heightMode = MeasureSpec.getMode(heightSpec)
        var measureWidth = -1
        var measureHeight = -1

        if (widthMode == MeasureSpec.EXACTLY) {
            measureWidth = widthSize
            if (heightMode == MeasureSpec.EXACTLY) {
                measureHeight = heightSize
            } else {
                measureHeight = (widthSize / ratio).toInt()
                if (heightMode == MeasureSpec.AT_MOST) {
                    measureHeight = min(measureHeight, heightSize)
                }
            }
        } else if (heightMode == MeasureSpec.EXACTLY) {
            measureHeight = heightSize
            measureWidth = (heightSize * ratio).toInt()
            if (widthMode == MeasureSpec.AT_MOST) {
                measureWidth = min(measureWidth, widthSize)
            }
        }

        if (measureWidth == -1 || measureHeight == -1) {
            super.onMeasure(widthSpec, heightSpec)
        } else {
            setMeasuredSize(measureWidth, measureHeight)
        }
    }

    override fun onSizeChanged(newW: Int, newH: Int, oldW: Int, oldH: Int) {
        scaleOffsetDirty = true
        positionInRootDirty = true
    }

    override fun onPositionInRootChanged(x: Int, y: Int, oldX: Int, oldY: Int) {
        positionInRootDirty = true

        val texture = imageTexture
        if (texture != null) {
            getValidRect(validRect)
            if (!validRect.isEmpty) {
                texture.start()
            } else {
                texture.stop()
            }
        }
    }

    override fun getScaleDefault(scaleDefault: FloatArray) {
        if (imageTexture == null) {
            return
        }

        scaleDefault[0] = 1.0f
        scaleDefault[1] = width.toFloat() / textureWidth
        scaleDefault[2] = height.toFloat() / textureHeight
        scaleDefault[3] = max(scaleDefault[1], scaleDefault[2]) * 2

        scaleDefault[0] = MathUtils.clamp(scaleDefault[0], SCALE_MIN, SCALE_MAX)
        scaleDefault[1] = MathUtils.clamp(scaleDefault[1], SCALE_MIN, SCALE_MAX)
        scaleDefault[2] = MathUtils.clamp(scaleDefault[2], SCALE_MIN, SCALE_MAX)
        scaleDefault[3] = MathUtils.clamp(scaleDefault[3], SCALE_MIN, SCALE_MAX)

        Arrays.sort(scaleDefault)
    }

    override val isLoaded: Boolean
        get() = imageTexture != null

    override fun canFlingVertically(): Boolean {
        if (scaleOffsetDirty) {
            setScaleOffset(scaleMode, startPosition, scaleValue)
            if (scaleOffsetDirty) {
                return false
            }
        }

        return dstRect.top < 0.0f || dstRect.bottom > height
    }

    override fun canFlingHorizontally(): Boolean {
        if (scaleOffsetDirty) {
            setScaleOffset(scaleMode, startPosition, scaleValue)
            if (scaleOffsetDirty) {
                return false
            }
        }

        return dstRect.left < 0.0f || dstRect.right > width
    }

    override fun canFling(): Boolean {
        if (scaleOffsetDirty) {
            setScaleOffset(scaleMode, startPosition, scaleValue)
            if (scaleOffsetDirty) {
                return false
            }
        }

        return dstRect.left < 0.0f || dstRect.top < 0.0f || dstRect.right > width || dstRect.bottom > height
    }

    override fun getMaxDx(): Int {
        if (scaleOffsetDirty) {
            setScaleOffset(scaleMode, startPosition, scaleValue)
            if (scaleOffsetDirty) {
                return 0
            }
        }
        return max(0, -dstRect.left.toInt())
    }

    override fun getMinDx(): Int {
        if (scaleOffsetDirty) {
            setScaleOffset(scaleMode, startPosition, scaleValue)
            if (scaleOffsetDirty) {
                return 0
            }
        }
        return min(0, width - dstRect.right.toInt())
    }

    override fun getMaxDy(): Int {
        if (scaleOffsetDirty) {
            setScaleOffset(scaleMode, startPosition, scaleValue)
            if (scaleOffsetDirty) {
                return 0
            }
        }
        return max(0, -dstRect.top.toInt())
    }

    override fun getMinDy(): Int {
        if (scaleOffsetDirty) {
            setScaleOffset(scaleMode, startPosition, scaleValue)
            if (scaleOffsetDirty) {
                return 0
            }
        }
        return min(0, height - dstRect.bottom.toInt())
    }

    /**
     * Copies the current destination rect of the rendered image (view-local
     * coordinates, scale/offset applied) into `out`. Additive read-only
     * accessor for page-transform snapshots; false when no image is loaded.
     * "Loaded" here means texture-attached (`imageTexture != null`),
     * which can lead the page's visibility state by a frame — the rect tracks
     * the texture's draw destination, not visual visibility.
     */
    @JvmName("getImageRect")
    internal fun getImageRect(out: RectF): Boolean {
        if (!isLoaded) {
            return false
        }
        out.set(dstRect)
        return true
    }

    /**
     * If target is shorter then screen, make it in screen center. If target is
     * longer then parent, make sure target fill parent over
     */
    private fun adjustPosition() {
        val dst = dstRect
        val screenWidth = width
        val screenHeight = height
        val targetWidth = dst.width()
        val targetHeight = dst.height()

        if (targetWidth > screenWidth) {
            var fixXOffset = dst.left
            if (fixXOffset > 0) {
                dst.left -= fixXOffset
                dst.right -= fixXOffset
            } else {
                fixXOffset = screenWidth - dst.right
                if (fixXOffset > 0) {
                    dst.left += fixXOffset
                    dst.right += fixXOffset
                }
            }
        } else {
            val left = (screenWidth - targetWidth) / 2
            dst.offsetTo(left, dst.top)
        }
        if (targetHeight > screenHeight) {
            var fixYOffset = dst.top
            if (fixYOffset > 0) {
                dst.top -= fixYOffset
                dst.bottom -= fixYOffset
            } else {
                fixYOffset = screenHeight - dst.bottom
                if (fixYOffset > 0) {
                    dst.top += fixYOffset
                    dst.bottom += fixYOffset
                }
            }
        } else {
            val top = (screenHeight - targetHeight) / 2
            dst.offsetTo(dst.left, top)
        }
    }

    fun setScaleOffset(scaleMode: Int, startPosition: Int, scaleValue: Float) {
        this.scaleMode = scaleMode
        this.startPosition = startPosition
        this.scaleValue = scaleValue

        val viewport = spread
        if (viewport != null) {
            applySpread(viewport)
            return
        }

        val screenWidth = width
        val screenHeight = height

        if (imageTexture == null || screenWidth == 0 || screenHeight == 0) {
            scaleOffsetDirty = true
            return
        }

        val texWidth = textureWidth
        val texHeight = textureHeight

        // Set scale
        var targetWidth: Float
        var targetHeight: Float
        when (scaleMode) {
            SCALE_ORIGIN -> {
                scale = 1.0f
                targetWidth = texWidth.toFloat()
                targetHeight = texHeight.toFloat()
            }
            SCALE_FIT_WIDTH -> {
                scale = screenWidth.toFloat() / texWidth
                targetWidth = screenWidth.toFloat()
                targetHeight = texHeight * scale
            }
            SCALE_FIT_HEIGHT -> {
                scale = screenHeight.toFloat() / texHeight
                targetWidth = texWidth * scale
                targetHeight = screenHeight.toFloat()
            }
            SCALE_FIT -> {
                val scaleX = screenWidth.toFloat() / texWidth
                val scaleY = screenHeight.toFloat() / texHeight
                if (scaleX < scaleY) {
                    scale = scaleX
                    targetWidth = screenWidth.toFloat()
                    targetHeight = texHeight * scaleX
                } else {
                    scale = scaleY
                    targetWidth = texWidth * scaleY
                    targetHeight = screenHeight.toFloat()
                }
            }
            // SCALE_FIXED and anything else
            else -> {
                scale = scaleValue
                targetWidth = texWidth * scaleValue
                targetHeight = texHeight * scaleValue
            }
        }

        // adjust scale, not too big, not too small
        if (scale < SCALE_MIN) {
            scale = SCALE_MIN
            targetWidth = texWidth * SCALE_MIN
            targetHeight = texHeight * SCALE_MIN
        } else if (scale > SCALE_MAX) {
            scale = SCALE_MAX
            targetWidth = texWidth * SCALE_MAX
            targetHeight = texHeight * SCALE_MAX
        }

        placeAt(startPosition, screenWidth, screenHeight, targetWidth, targetHeight)

        // adjust position
        adjustPosition()

        initialScale = scale
        scaleOffsetDirty = false
        positionInRootDirty = true
    }

    /** Puts dstRect, targetWidth x targetHeight, at [startPosition] in the view. */
    private fun placeAt(startPosition: Int, screenWidth: Int, screenHeight: Int, targetWidth: Float, targetHeight: Float) {
        // Set dstRect.left and dstRect.top
        val dst = dstRect
        when (startPosition) {
            START_POSITION_TOP_LEFT -> {
                dst.left = 0f
                dst.top = 0f
            }
            START_POSITION_TOP_RIGHT -> {
                dst.left = screenWidth - targetWidth
                dst.top = 0f
            }
            START_POSITION_BOTTOM_LEFT -> {
                dst.left = 0f
                dst.top = screenHeight - targetHeight
            }
            START_POSITION_BOTTOM_RIGHT -> {
                dst.left = screenWidth - targetWidth
                dst.top = screenHeight - targetHeight
            }
            // START_POSITION_CENTER and anything else
            else -> {
                dst.left = (screenWidth - targetWidth) / 2
                dst.top = (screenHeight - targetHeight) / 2
            }
        }

        // Set dstRect.right and dstRect.bottom
        dst.right = dst.left + targetWidth
        dst.bottom = dst.top + targetHeight
    }

    override fun scroll(dx: Int, dy: Int, remain: IntArray) {
        // Only work after layout
        if (scaleOffsetDirty) {
            setScaleOffset(scaleMode, startPosition, scaleValue)
        }
        if (scaleOffsetDirty) {
            remain[0] = dx
            remain[1] = dy
            return
        }

        val dst = dstRect
        val screenWidth = width
        val screenHeight = height
        val targetWidth = dst.width()
        val targetHeight = dst.height()

        if (targetWidth > screenWidth) {
            dst.left -= dx
            dst.right -= dx

            var fixXOffset = dst.left
            if (fixXOffset > 0) {
                dst.left -= fixXOffset
                dst.right -= fixXOffset
                remain[0] = -fixXOffset.toInt()
            } else {
                fixXOffset = screenWidth - dst.right
                if (fixXOffset > 0) {
                    dst.left += fixXOffset
                    dst.right += fixXOffset
                    remain[0] = fixXOffset.toInt()
                } else {
                    remain[0] = 0
                }
            }
        } else {
            remain[0] = dx
        }
        if (targetHeight > screenHeight) {
            dst.top -= dy
            dst.bottom -= dy

            var fixYOffset = dst.top
            if (fixYOffset > 0) {
                dst.top -= fixYOffset
                dst.bottom -= fixYOffset
                remain[1] = -fixYOffset.toInt()
            } else {
                fixYOffset = screenHeight - dst.bottom
                if (fixYOffset > 0) {
                    dst.top += fixYOffset
                    dst.bottom += fixYOffset
                    remain[1] = fixYOffset.toInt()
                } else {
                    remain[1] = 0
                }
            }
        } else {
            remain[1] = dy
        }

        if (dx != remain[0] || dy != remain[1]) {
            positionInRootDirty = true
            invalidate()
        }
    }

    override fun scale(focusX: Float, focusY: Float, scale: Float) {
        // Only work after layout
        if (scaleOffsetDirty) {
            setScaleOffset(scaleMode, startPosition, scaleValue)
        }
        if (scaleOffsetDirty) {
            return
        }
        // A clean scale offset means setScaleOffset saw a texture.
        if (imageTexture == null) return

        // Already at a limit and asked to go further past it.
        if (this.scale == SCALE_MAX && scale >= 1.0f) {
            return
        }
        if (this.scale == SCALE_MIN && scale < 1.0f) {
            return
        }

        var newScale = this.scale * scale
        newScale = MathUtils.clamp(newScale, SCALE_MIN, SCALE_MAX)
        this.scale = newScale
        val dst = dstRect
        val left = (focusX - ((focusX - dst.left) * scale))
        val top = (focusY - ((focusY - dst.top) * scale))
        dst.set(
            left,
            top,
            // The shown (cropped) width: the texture's own would stretch a
            // split half to twice its width.
            (left + (textureWidth * newScale)),
            (top + (textureHeight * newScale))
        )

        // adjust position
        adjustPosition()

        positionInRootDirty = true
        invalidate()
    }

    private fun applyPositionInRoot(texture: ImageTexture) {
        // dst is where the shown columns go; the source rect is lerped across
        // those columns only, so nothing outside a crop is ever drawn.
        val srcLeft = cropLeftTexel
        val srcRight = cropRightTexel
        // The page as shown (turned): the source rects below are in its
        // coordinates and mapped to the texture's at the end.
        val height = textureHeight
        val dst = dstRect
        val dstActual = dstActualRect
        val srcActual = srcActualRect

        dstActual.set(dst)
        getValidRect(validRect)
        if (dstActual.intersect(
                validRect.left.toFloat(),
                validRect.top.toFloat(),
                validRect.right.toFloat(),
                validRect.bottom.toFloat()
            )
        ) {
            // The int lerp overload, as in Java: the source edges are whole texels.
            srcActual.left = MathUtils.lerp(
                srcLeft,
                srcRight,
                MathUtils.delerp(dst.left, dst.right, dstActual.left)
            ).toFloat()
            srcActual.right = MathUtils.lerp(
                srcLeft,
                srcRight,
                MathUtils.delerp(dst.left, dst.right, dstActual.right)
            ).toFloat()
            srcActual.top = MathUtils.lerp(
                0,
                height,
                MathUtils.delerp(dst.top, dst.bottom, dstActual.top)
            ).toFloat()
            srcActual.bottom = MathUtils.lerp(
                0,
                height,
                MathUtils.delerp(dst.top, dst.bottom, dstActual.bottom)
            ).toFloat()
        } else {
            // Can't be seen, set src and dst empty
            srcActual.setEmpty()
            dstActual.setEmpty()
        }

        // Tell the texture where the screen is, so it uploads the tiles near
        // it first and releases those far away (audit 2026-10-13 PERF-02).
        val root = getGLRoot()
        if (root != null) {
            getPositionInRoot(rootPosition)
            TileRegions.screenInTexture(
                screenInTexture, dst, rootPosition[0], rootPosition[1],
                root.getWidth(), root.getHeight(), srcRight - srcLeft, height
            )
            if (!screenInTexture.isEmpty) {
                screenInTexture.offset(srcLeft.toFloat(), 0f)
            }
        } else {
            screenInTexture.setEmpty()
        }
        if (turn.degrees == PageRotation.ROTATION_0) {
            texture.setScreenRegion(screenInTexture, srcLeft.toFloat(), srcRight.toFloat())
        } else {
            turn.place(texture, srcActual, dstActual, screenInTexture, srcLeft, srcRight, height)
        }

        positionInRootDirty = false
    }

    override fun onRender(canvas: GLCanvas) {
        val texture = imageTexture ?: return

        val viewport = spread
        if (viewport != null) {
            // The partner page or a gesture moved the shared viewport.
            if (scaleOffsetDirty || viewport.version != spreadVersion) {
                applySpread(viewport)
            }
        } else if (scaleOffsetDirty) {
            setScaleOffset(scaleMode, startPosition, scaleValue)
        }

        if (positionInRootDirty) {
            applyPositionInRoot(texture)
        }

        if (srcActualRect.isEmpty) {
            return
        }
        if (turn.degrees == PageRotation.ROTATION_0) {
            texture.draw(canvas, srcActualRect, dstActualRect)
        } else {
            turn.draw(canvas, texture, dstActualRect)
        }
    }

    override fun invalidateImageTexture(who: ImageTexture) {
        invalidate()
    }

    companion object {
        // UPSTREAM-LEGACY: scale limits are currently hardcoded, sufficient for all use cases
        private const val SCALE_MIN = 1 / 10.0f
        private const val SCALE_MAX = 10.0f

        const val SCALE_ORIGIN = 0
        const val SCALE_FIT_WIDTH = 1
        const val SCALE_FIT_HEIGHT = 2
        const val SCALE_FIT = 3
        const val SCALE_FIXED = 4

        const val START_POSITION_TOP_LEFT = 0
        const val START_POSITION_TOP_RIGHT = 1
        const val START_POSITION_BOTTOM_LEFT = 2
        const val START_POSITION_BOTTOM_RIGHT = 3
        const val START_POSITION_CENTER = 4

        private const val ALPHA_ANIMATION_DURING = 300L
    }
}
