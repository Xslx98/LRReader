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

import com.lanraragi.framework.lib.glview.image.ImageTexture
import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.view.GLRootView

open class SimpleAdapter(
    glRootView: GLRootView,
    private val provider: GalleryProvider,
) : GalleryView.Adapter(), GalleryProvider.Listener {

    private val uploader: ImageTexture.Uploader = ImageTexture.Uploader(glRootView)

    fun clearUploader() {
        uploader.clear()
    }

    override fun onBind(view: GalleryPageView, index: Int) {
        // The other half of a split page already shows the image: share it,
        // no provider round trip (and no re-decode of an uncached page).
        if (bindFromSibling(view, index)) return
        provider.request(index)
        view.render(PageCellState.Wait, index + 1)
    }

    private fun bindFromSibling(view: GalleryPageView, index: Int): Boolean {
        val wrapper = loadedImageOf(index) ?: return false
        // An animated page is never split; never give it a second texture.
        if (wrapper.animated || !wrapper.obtain()) return false
        val imageTexture = ImageTexture(wrapper)
        uploader.addTexture(imageTexture)
        view.render(PageCellState.Loaded, index + 1, imageTexture)
        return true
    }

    // The image a page view bound to [index] shows. bind sets view.index
    // after onBind, so this never finds the view being bound.
    private fun loadedImageOf(index: Int): ImageWrapper? {
        var occurrence = 0
        while (true) {
            val page = findPageByIndex(index, occurrence++) ?: return null
            val wrapper = page.imageView.imageTexture?.wrapper
            if (page.isLoaded && wrapper != null) return wrapper
        }
    }

    override fun onUnbind(view: GalleryPageView, index: Int) {
        // The other half of a split page still waits for this page: keep its request.
        if (!hasOtherPage(index, view)) {
            provider.cancelRequest(index)
        }
        view.reset()
    }

    private fun hasOtherPage(index: Int, view: GalleryPageView): Boolean {
        var occurrence = 0
        while (true) {
            val page = findPageByIndex(index, occurrence++) ?: return false
            if (page !== view) return true
        }
    }

    override fun getError(): String? = provider.getError()

    override fun size(): Int = provider.size()

    override fun pageAspect(index: Int): Float = provider.pageAspect(index)

    override fun isPairBreak(index: Int): Boolean = provider.isPairBreak(index)

    override fun isAnimatedPage(index: Int): Boolean = provider.isAnimatedPage(index)

    override val canRotatePages: Boolean
        get() = provider.straightenSideways

    override fun pageRotation(index: Int): Int = provider.pageRotation(index)

    override fun isUnsplitPage(index: Int): Boolean = provider.isUnsplitPage(index)

    override fun rotatePage(index: Int, delta: Int) = provider.rotatePage(index, delta)

    override fun togglePageSplit(index: Int) = provider.togglePageSplit(index)

    override fun onPageSizesChanged() {
        galleryView?.onPageSizesChanged()
    }

    override fun onDataChanged() {
        galleryView?.onDataChanged()
    }

    /*
     * Every listener call below reaches each page view bound to the index:
     * the two halves of a split wide page are two views of one page.
     *
     * A wait, percent or failure for a page view that already shows its image
     * is dropped (unless a failure): it can be re-delivered for a visible,
     * loaded page (cache-eviction re-bind, preload churn, the recycled-image
     * re-request path), and tearing it down to the spinner was the visible
     * image -> white -> image flicker. A decode genuinely in flight replaces
     * the image in place when it lands. A failure is not guarded: the page
     * menu's Refresh drops the cached page and re-requests it, and when that
     * fails the error text (tap to retry) must replace the stale image.
     */

    override fun onPageWait(index: Int) {
        var occurrence = 0
        while (true) {
            val page = findPageByIndex(index, occurrence++) ?: return
            if (!page.isLoaded) page.render(PageCellState.Wait, index + 1)
        }
    }

    override fun onPagePercent(index: Int, percent: Float) {
        val state = PageCellState.Progress(percent)
        var occurrence = 0
        while (true) {
            val page = findPageByIndex(index, occurrence++) ?: return
            if (!page.isLoaded) page.render(state, index + 1)
        }
    }

    override fun onPageSucceed(index: Int, image: ImageWrapper) {
        var found = false
        var shown = false
        var occurrence = 0
        while (true) {
            val page = findPageByIndex(index, occurrence++) ?: break
            found = true
            when (deliver(page, index, image, shown)) {
                DELIVERED -> shown = true
                RECYCLED -> {
                    // The image is recycled, request again.
                    // UPSTREAM-LEGACY: potential infinite request loop if adapter keeps returning RESULT_ERROR
                    provider.request(index)
                    return
                }
            }
        }
        if (shown) {
            // The decode recorded the page's size (GalleryProvider.pageAspect).
            galleryView?.onPageAspectKnown(index)
        } else if (!found && image.isUncached) {
            // The target page is no longer bound (scrolled away before the
            // decode finished). An animated image (or one bigger than the
            // whole cache budget) is never cached, so its refcount is still 0
            // and nothing else will recycle it — release it here to free the
            // native memory. Other pages are held by the provider's LRU cache
            // and recycled on eviction.
            image.release()
        }
    }

    /** Shows [image] in [page]; [shown] when another view of the page shows it already. */
    private fun deliver(page: GalleryPageView, index: Int, image: ImageWrapper, shown: Boolean): Int {
        // Already showing this very image (the other half took it from here):
        // a re-delivery would replay the fade-in. A new image (the page
        // menu's Refresh) still replaces it.
        if (page.imageView.imageTexture?.wrapper === image) return DELIVERED
        // An animated image gets one texture: two would each advance its
        // frames. The pager shows the page whole once it learns this.
        if (shown && image.animated) return SKIPPED
        if (!image.obtain()) return RECYCLED
        val imageTexture = ImageTexture(image)
        uploader.addTexture(imageTexture)
        page.render(PageCellState.Loaded, index + 1, imageTexture)
        return DELIVERED
    }

    override fun onPageFailed(index: Int, error: String?) {
        val state = PageCellState.Error(error)
        var occurrence = 0
        while (true) {
            // The page was found through the gallery view, so it is set.
            val page = findPageByIndex(index, occurrence++) ?: return
            page.render(state, index + 1, galleryView = galleryView)
        }
    }

    override fun onDataChanged(index: Int) {
        val page = findPageByIndex(index, 0)
        if (page != null) {
            provider.request(index)
        }
    }

    private fun findPageByIndex(index: Int, occurrence: Int): GalleryPageView? =
        galleryView?.findPageByIndex(index, occurrence)

    private companion object {
        // What deliver did with an image.
        const val DELIVERED = 0
        const val SKIPPED = 1
        const val RECYCLED = 2
    }
}
