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

import com.lanraragi.framework.lib.glview.glrenderer.BasicTexture
import com.lanraragi.framework.lib.glview.image.GLImageMovableTextView
import com.lanraragi.framework.lib.glview.image.ImageMovableTextTexture
import com.lanraragi.framework.lib.glview.image.ImageTexture
import com.lanraragi.framework.lib.glview.view.Gravity
import com.lanraragi.framework.lib.glview.widget.GLFrameLayout
import com.lanraragi.framework.lib.glview.widget.GLLinearLayout
import com.lanraragi.framework.lib.glview.widget.GLProgressView
import com.lanraragi.framework.lib.glview.widget.GLTextureView

class GalleryPageView(
    pageTextTexture: ImageMovableTextTexture?,
    progressColor: Int,
    progressBgColor: Int,
    progressSize: Int,
    private val minHeight: Int,
    infoInterval: Int,
) : GLFrameLayout() {

    @get:JvmName("getImageView")
    internal val imageView: ImageView
    private val info: GLLinearLayout
    private val pageText: GLImageMovableTextView
    private val errorView: GLTextureView
    private val progressView: GLProgressView

    @get:JvmName("getIndex")
    @set:JvmName("setIndex")
    internal var index = INVALID_INDEX

    /** What the cell shows; changed only by [render] and [reset]. */
    var state: PageCellState = PageCellState.Wait
        private set

    init {
        // Add image
        imageView = ImageView()
        var glp = GravityLayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addComponent(imageView, glp)

        // Add other panel
        info = GLLinearLayout()
        info.orientation = GLLinearLayout.VERTICAL
        info.interval = infoInterval
        glp = GravityLayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        glp.gravity = Gravity.CENTER
        addComponent(info, glp)

        // Add page
        pageText = GLImageMovableTextView()
        pageText.setTextTexture(pageTextTexture)
        var lp = GLLinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        lp.gravity = Gravity.CENTER_HORIZONTAL
        info.addComponent(pageText, lp)

        // Add error
        errorView = GLTextureView()
        lp = GLLinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        lp.gravity = Gravity.CENTER_HORIZONTAL
        info.addComponent(errorView, lp)

        // Add progress
        progressView = GLProgressView()
        progressView.setBgColor(progressBgColor)
        progressView.setColor(progressColor)
        progressView.minimumWidth = progressSize
        progressView.minimumHeight = progressSize
        lp = GLLinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        lp.gravity = Gravity.CENTER_HORIZONTAL
        info.addComponent(progressView, lp)

        // A fresh cell shows nothing but the info panel: no error text to take taps.
        clearError()
    }

    // The height of the actual image may be smaller than minHeight.
    // Set min height as 0 when the image is visible.
    // For PageLayoutManager, min height is useless.
    override fun getSuggestedMinimumHeight(): Int = if (state == PageCellState.Loaded) 0 else minHeight

    // The half of a two-page spread this page is shown in (SpreadViewport.LEFT
    // or RIGHT), or INFO_CENTRED for a page of its own. The page view spans
    // the whole slot either way, so the number, spinner and error move to the
    // centre of the page's half.
    private var infoSide = INFO_CENTRED

    internal fun setInfoSide(side: Int) {
        if (infoSide != side) {
            infoSide = side
            requestLayout()
        }
    }

    override fun onLayout(changeSize: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changeSize, left, top, right, bottom)
        val side = infoSide
        if (side != INFO_CENTRED && info.visibility != GONE) {
            val infoWidth = info.measuredWidth
            val centre = if (side == SpreadViewport.LEFT) width / 4 else width * 3 / 4
            val infoLeft = centre - infoWidth / 2
            val infoTop = info.bounds().top
            info.layout(infoLeft, infoTop, infoLeft + infoWidth, infoTop + info.measuredHeight)
        }
    }

    /**
     * Shows [state] for page number [page] (1-indexed). [image] is the
     * texture of a [PageCellState.Loaded] page and ignored otherwise; an
     * error message needs the [galleryView] to draw its text.
     */
    internal fun render(state: PageCellState, page: Int, image: ImageTexture? = null, galleryView: GalleryView? = null) {
        this.state = state
        if (state == PageCellState.Loaded) showImage() else showInfo()
        setImage(if (state == PageCellState.Loaded) image else null)
        setPage(page)
        when (state) {
            PageCellState.Wait -> {
                progressView.visibility = VISIBLE
                progressView.isIndeterminate = true
            }
            is PageCellState.Progress -> {
                progressView.visibility = VISIBLE
                progressView.isIndeterminate = false
                progressView.setProgress(state.fraction)
            }
            PageCellState.Loaded, is PageCellState.Error -> progressView.visibility = GONE
        }
        val message = (state as? PageCellState.Error)?.message
        if (message != null && galleryView != null) setError(message, galleryView) else clearError()
    }

    /** The cell leaves its page (unbind): no image, no error, waiting, uncropped, unturned. */
    internal fun reset() {
        state = PageCellState.Wait
        setImage(null)
        clearError()
        imageView.setHorizontalCrop(0f, 1f)
        imageView.setPageRotation(PageRotation.ROTATION_0)
    }

    private fun showImage() {
        imageView.visibility = VISIBLE
        info.visibility = GONE
    }

    private fun showInfo() {
        // For image valid rect
        imageView.visibility = INVISIBLE
        info.visibility = VISIBLE
    }

    private fun unbindImage() {
        val texture = imageView.imageTexture
        if (texture != null) {
            imageView.imageTexture = null
            texture.recycle()
        }
    }

    private fun setImage(imageTexture: ImageTexture?) {
        unbindImage()
        if (imageTexture != null) {
            imageView.imageTexture = imageTexture
        }
    }

    private fun setPage(page: Int) {
        pageText.visibility = VISIBLE
        pageText.setText(page.toString())
    }

    private fun unbindError() {
        val texture = errorView.texture
        if (texture != null) {
            errorView.texture = null
            if (texture is BasicTexture) {
                texture.recycle()
            }
        }
    }

    private fun clearError() {
        unbindError()
        errorView.visibility = GONE
    }

    private fun setError(error: String, galleryView: GalleryView) {
        unbindError()
        errorView.visibility = VISIBLE
        galleryView.bindErrorView(errorView, error)
    }

    @get:JvmName("isLoaded")
    internal val isLoaded: Boolean
        get() = state == PageCellState.Loaded

    /** Error text is on screen (a failure with a message). */
    @get:JvmName("isError")
    internal val isError: Boolean
        get() = (state as? PageCellState.Error)?.message != null

    @JvmName("isUnderInfo")
    internal fun isUnderInfo(x: Float, y: Float): Boolean = info.bounds().contains(x.toInt(), y.toInt())

    companion object {
        const val INVALID_INDEX = -1

        internal const val INFO_CENTRED = -1
    }
}
