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

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import android.util.Log
import android.view.MotionEvent
import androidx.annotation.IntDef
import androidx.core.util.Pools
import com.lanraragi.framework.lib.glview.annotation.RenderThread
import com.lanraragi.framework.lib.glview.glrenderer.BasicTexture
import com.lanraragi.framework.lib.glview.glrenderer.GLCanvas
import com.lanraragi.framework.lib.glview.glrenderer.StringTexture
import com.lanraragi.framework.lib.glview.image.ImageMovableTextTexture
import com.lanraragi.framework.lib.glview.util.GalleryUtils
import com.lanraragi.framework.lib.glview.view.AnimationTime
import com.lanraragi.framework.lib.glview.view.GLRoot
import com.lanraragi.framework.lib.glview.view.GLView
import com.lanraragi.framework.lib.glview.widget.GLEdgeView
import com.lanraragi.framework.lib.glview.widget.GLProgressView
import com.lanraragi.framework.lib.glview.widget.GLTextureView
import com.lanraragi.framework.util.MathUtils
import java.util.Collections

@Suppress("LargeClass") // the gesture queue, fill gate and layout-manager switch share one render-thread state
class GalleryView private constructor(build: Builder) : GLView(), GestureRecognizer.Listener {

    @IntDef(LAYOUT_LEFT_TO_RIGHT, LAYOUT_RIGHT_TO_LEFT, LAYOUT_TOP_TO_BOTTOM)
    @Retention(AnnotationRetention.SOURCE)
    annotation class LayoutMode

    @IntDef(SPREAD_OFF, SPREAD_LANDSCAPE, SPREAD_ALWAYS)
    @Retention(AnnotationRetention.SOURCE)
    annotation class SpreadMode

    @IntDef(SPLIT_OFF, SPLIT_PORTRAIT)
    @Retention(AnnotationRetention.SOURCE)
    annotation class SplitMode

    @IntDef(SCALE_ORIGIN, SCALE_FIT_WIDTH, SCALE_FIT_HEIGHT, SCALE_FIT, SCALE_FIXED)
    @Retention(AnnotationRetention.SOURCE)
    annotation class ScaleMode

    @IntDef(
        START_POSITION_TOP_LEFT, START_POSITION_TOP_RIGHT, START_POSITION_BOTTOM_LEFT,
        START_POSITION_BOTTOM_RIGHT, START_POSITION_CENTER,
    )
    @Retention(AnnotationRetention.SOURCE)
    annotation class StartPosition

    private val context: Context = build.context
    private var adapter: Adapter? = build.adapter
    private val gestureRecognizer: GestureRecognizer
    private val listener: Listener? = build.listener

    private var pageTextTexture: ImageMovableTextTexture? = null

    private var pagerLayoutManager: PagerLayoutManager? = null
    private var scrollLayoutManager: ScrollLayoutManager? = null
    private var layoutManager: LayoutManager? = null

    private val transformScratch: MutableList<PageTransform> = ArrayList()

    /**
     * Main-thread-safe snapshot of the visible pages' image rects
     * (GalleryView-local coordinates). Updated after each render pass;
     * change notifications arrive via Listener.onPageTransformsChanged().
     */
    @Volatile
    var pageTransforms: List<PageTransform> = Collections.emptyList()
        private set

    // Off by default: matches the stamps overlay's hidden default; see
    // setPageTransformCollectionEnabled(boolean).
    @Volatile
    private var pageTransformCollectionEnabled = false

    @get:JvmName("getEdgeView")
    internal val edgeView: GLEdgeView
    private val galleryPageViewPool = Pools.SimplePool<GalleryPageView>(PAGE_POOL_SPREAD)

    // Render-thread only: page views in the pool. Single pages keep the old
    // pool of PAGE_POOL; spreads bind up to six pages, so a full rebind (a
    // data change) recycles them all instead of allocating.
    private var pooledPages = 0
    private var progressCache: GLProgressView? = null
    private var errorViewCache: GLTextureView? = null

    private val pageBackgroundColor: Int = build.backgroundColor
    private var pagerInterval: Int = build.pagerInterval
    private var scrollInterval: Int = build.scrollInterval
    private val pageMinHeight: Int = build.pageMinHeight
    private val pageInfoInterval: Int = build.pageInfoInterval
    private val progressColor: Int = build.progressColor
    private val progressSize: Int = build.progressSize
    private val pageTextColor: Int = build.pageTextColor
    private val pageTextSize: Int = build.pageTextSize
    private val pageTextTypeface: Typeface = build.pageTextTypeface
    private val errorTextSize: Int = build.errorTextSize
    private val errorTextColor: Int = build.errorTextColor

    @get:JvmName("getDefaultErrorStr")
    internal val defaultErrorStr: String = build.defaultErrorString

    @get:JvmName("getEmptyStr")
    internal val emptyStr: String = build.emptyString

    private var requestFillEnabled = true
    private var fillRequested = false
    private var willFill = false

    /** The touch gesture in progress; render thread only (see [GestureMode]). */
    private var gesture = GestureMode.Idle

    /** The next onScroll is the first of its gesture; consumed by [isFirstScroll]. */
    private var firstScroll = false

    private val leftArea = Rect()
    private val rightArea = Rect()
    private val menuArea = Rect()
    private val sliderArea = Rect()

    // Set on the render thread (METHOD_SET_LAYOUT_MODE), read on the main
    // thread too ([layoutMode]: the reader's scroll saves and jumps).
    @Volatile
    private var currentLayoutMode: Int = build.layoutMode
    private var scaleMode: Int = build.scaleMode
    private var startPosition: Int = build.startPosition
    private var index: Int = MathUtils.clamp(build.startPage, 0, Int.MAX_VALUE)

    // Calls posted from the UI thread for the render thread; see RenderCallQueue.
    private val renderCalls = RenderCallQueue()

    /** Sampled with the index on the render thread. A resize cancels earlier navigation intent. */
    @Volatile
    var restoringPosition = false
        private set

    /** The reconciled source page, independent of the spread's first visible index. */
    var restoredSourcePage = -1
        private set

    private var hasShownPage = false
    private var navigation = false

    private fun navigate() {
        navigation = hasShownPage
        restoringPosition = false
    }

    private fun relayout() {
        if (hasShownPage) restoringPosition = true
    }

    // Render-thread only: the last index reported to onUpdateCurrentIndex.
    private var currentIndex = GalleryPageView.INVALID_INDEX

    // Render-thread only: the last page of the spread last reported to
    // onUpdateCurrentSpread, or currentIndex while one page is shown.
    private var currentLastIndex = GalleryPageView.INVALID_INDEX

    // Render-thread only: the token of a jumpToPage whose landing is not
    // reported yet, or NO_LANDING_TOKEN. A newer jump replaces it.
    private var pendingLandingToken = NO_LANDING_TOKEN

    // Render-thread only: two-page spreads in the pager modes.
    @SpreadMode
    private var spreadMode = SPREAD_OFF

    // Render-thread only: the half of the current page last reported to
    // onUpdateCurrentSplit (HALF_WHOLE while no half is shown).
    private var currentHalf = HALF_WHOLE

    // Render-thread only: wide pages read as two halves in portrait.
    @SplitMode
    private var splitMode = SPLIT_OFF

    // Render-thread only: setSpreadPairing's packed argument, kept for a
    // pager made later. First page alone, not shifted, no parity.
    private var spreadPairing = 1

    // ScrollPosition.pack of the latest page and intra-page scroll
    // fraction, published from the render thread after each fill.
    @Volatile
    private var scrollPositionBits = ScrollPosition.pack(GalleryPageView.INVALID_INDEX, 0f)

    /**
     * Latest first visible page and its intra-page scroll fraction, from one
     * frame. Read by UI-thread callers to persist a precise resume point on
     * exit; safe to read from any thread (a single volatile load). The
     * fraction is always 0 in pager modes.
     */
    val currentScrollPosition: ScrollPosition
        get() = ScrollPosition.unpack(scrollPositionBits)

    /**
     * While two-page spreads are on, the pairing parity of the spread on
     * screen (0 or 1: its first page's distance from the last pair break, mod
     * 2), for the app to store with the book and hand back through
     * [setSpreadPairing]. A wide page shown alone has one too; -1 only while
     * spreads are off (setting, shape or long-strip mode). Published after
     * each render, before the listener hears of a new index; safe to read
     * from any thread.
     */
    @Volatile
    var currentSpreadParity = PARITY_UNKNOWN
        private set

    init {
        build.adapter.setGalleryView(this)
        gestureRecognizer = GestureRecognizer(context, this)
        edgeView = GLEdgeView(build.edgeColor)

        backgroundColor = pageBackgroundColor
    }

    class Builder(
        @JvmField internal val context: Context,
        @JvmField internal val adapter: Adapter,
    ) {

        @JvmField internal var listener: Listener? = null

        @JvmField internal var layoutMode = LAYOUT_LEFT_TO_RIGHT

        @JvmField internal var scaleMode = SCALE_FIT

        @JvmField internal var startPosition = START_POSITION_TOP_LEFT

        @JvmField internal var startPage = 0

        @JvmField internal var backgroundColor = Color.BLACK

        @JvmField internal var edgeColor = Color.WHITE

        @JvmField internal var pagerInterval = 48

        @JvmField internal var scrollInterval = 24

        @JvmField internal var pageMinHeight = 256

        @JvmField internal var pageInfoInterval = 24

        @JvmField internal var progressColor = Color.WHITE

        @JvmField internal var progressSize = 56

        @JvmField internal var pageTextColor = Color.WHITE

        @JvmField internal var pageTextSize = 56

        @JvmField internal var pageTextTypeface: Typeface = Typeface.DEFAULT

        @JvmField internal var errorTextColor = Color.RED

        @JvmField internal var errorTextSize = 24

        @JvmField internal var defaultErrorString = "Error"

        @JvmField internal var emptyString = "Empty"

        fun setListener(listener: Listener?): Builder {
            this.listener = listener
            return this
        }

        fun setLayoutMode(@LayoutMode layoutMode: Int): Builder {
            this.layoutMode = layoutMode
            return this
        }

        fun setScaleMode(@ScaleMode scaleMode: Int): Builder {
            this.scaleMode = scaleMode
            return this
        }

        fun setStartPosition(@StartPosition startPosition: Int): Builder {
            this.startPosition = startPosition
            return this
        }

        fun setStartPage(startPage: Int): Builder {
            this.startPage = startPage
            return this
        }

        fun setBackgroundColor(backgroundColor: Int): Builder {
            this.backgroundColor = backgroundColor
            return this
        }

        fun setEdgeColor(edgeColor: Int): Builder {
            this.edgeColor = edgeColor
            return this
        }

        fun setPagerInterval(pagerInterval: Int): Builder {
            this.pagerInterval = pagerInterval
            return this
        }

        fun setScrollInterval(scrollInterval: Int): Builder {
            this.scrollInterval = scrollInterval
            return this
        }

        fun setPageMinHeight(pageMinHeight: Int): Builder {
            this.pageMinHeight = pageMinHeight
            return this
        }

        fun setPageInfoInterval(pageInfoInterval: Int): Builder {
            this.pageInfoInterval = pageInfoInterval
            return this
        }

        fun setProgressColor(progressColor: Int): Builder {
            this.progressColor = progressColor
            return this
        }

        fun setProgressSize(progressSize: Int): Builder {
            this.progressSize = progressSize
            return this
        }

        fun setPageTextColor(pageTextColor: Int): Builder {
            this.pageTextColor = pageTextColor
            return this
        }

        fun setPageTextSize(pageTextSize: Int): Builder {
            this.pageTextSize = pageTextSize
            return this
        }

        fun setPageTextTypeface(pageTextTypeface: Typeface): Builder {
            this.pageTextTypeface = pageTextTypeface
            return this
        }

        fun setErrorTextColor(errorTextColor: Int): Builder {
            this.errorTextColor = errorTextColor
            return this
        }

        fun setErrorTextSize(errorTextSize: Int): Builder {
            this.errorTextSize = errorTextSize
            return this
        }

        fun setDefaultErrorString(defaultErrorString: String): Builder {
            this.defaultErrorString = defaultErrorString
            return this
        }

        fun setEmptyString(emptyString: String): Builder {
            this.emptyString = emptyString
            return this
        }

        fun build(): GalleryView = GalleryView(this)
    }

    private fun ensurePagerLayoutManager(): PagerLayoutManager {
        var pagerLayoutManager = this.pagerLayoutManager
        if (pagerLayoutManager == null) {
            pagerLayoutManager = PagerLayoutManager(
                context, this,
                scaleMode, startPosition, 1.0f, pagerInterval,
            )
            pagerLayoutManager.setSpreadMode(spreadMode)
            pagerLayoutManager.setSplitMode(splitMode)
            applySpreadPairing(pagerLayoutManager)
            this.pagerLayoutManager = pagerLayoutManager
        }
        return pagerLayoutManager
    }

    private fun ensureScrollLayoutManager(): ScrollLayoutManager {
        var scrollLayoutManager = this.scrollLayoutManager
        if (scrollLayoutManager == null) {
            scrollLayoutManager = ScrollLayoutManager(context, this, scrollInterval)
            this.scrollLayoutManager = scrollLayoutManager
        }
        return scrollLayoutManager
    }

    private fun attachLayoutManager() {
        if (null != layoutManager) {
            return
        }
        // Without a layout manager, GalleryView holds the adapter.
        val adapter = this.adapter ?: throw AssertionError("The adapter is null")

        when (currentLayoutMode) {
            LAYOUT_LEFT_TO_RIGHT -> {
                val pagerLayoutManager = ensurePagerLayoutManager()
                pagerLayoutManager.setMode(PagerLayoutManager.MODE_LEFT_TO_RIGHT)
                pagerLayoutManager.onAttach(adapter)
                pagerLayoutManager.setCurrentIndex(index)
                this.adapter = null
                layoutManager = pagerLayoutManager
            }
            LAYOUT_RIGHT_TO_LEFT -> {
                val pagerLayoutManager = ensurePagerLayoutManager()
                pagerLayoutManager.setMode(PagerLayoutManager.MODE_RIGHT_TO_LEFT)
                pagerLayoutManager.onAttach(adapter)
                pagerLayoutManager.setCurrentIndex(index)
                this.adapter = null
                layoutManager = pagerLayoutManager
            }
            LAYOUT_TOP_TO_BOTTOM -> {
                val scrollLayoutManager = ensureScrollLayoutManager()
                scrollLayoutManager.onAttach(adapter)
                scrollLayoutManager.setCurrentIndex(index)
                this.adapter = null
                layoutManager = scrollLayoutManager
            }
        }

        requestFill()
    }

    private fun detachLayoutManager() {
        val layoutManager = this.layoutManager ?: return

        index = layoutManager.internalCurrentIndex
        adapter = layoutManager.onDetach()
        this.layoutManager = null
    }

    // Internal for GalleryViewResizeTest (no GLRoot in a JVM test).
    @JvmName("onAttachToRootInternal")
    internal fun onAttachToRootInternal() {
        if (null == pageTextTexture) {
            pageTextTexture = ImageMovableTextTexture.create(
                pageTextTypeface,
                pageTextSize, pageTextColor,
                charArrayOf('0', '1', '2', '3', '4', '5', '6', '7', '8', '9'),
            )
        }
        attachLayoutManager()
    }

    private fun setPagerIntervalInternal(interval: Int) {
        relayout()
        pagerInterval = interval
        pagerLayoutManager?.setInterval(interval)
    }

    private fun setSpreadModeInternal(@SpreadMode spreadMode: Int) {
        relayout()
        this.spreadMode = spreadMode
        pagerLayoutManager?.setSpreadMode(spreadMode)
    }

    private fun setSplitModeInternal(@SplitMode splitMode: Int) {
        relayout()
        this.splitMode = splitMode
        pagerLayoutManager?.setSplitMode(splitMode)
    }

    private fun setScrollIntervalInternal(interval: Int) {
        relayout()
        scrollInterval = interval
        scrollLayoutManager?.setInterval(interval)
    }

    override fun onAttachToRoot(root: GLRoot) {
        super.onAttachToRoot(root)
        edgeView.onAttachToRoot(root)
        postMethod(METHOD_ON_ATTACH_TO_ROOT)
    }

    override fun onDetachFromRoot() {
        // When detached, render() will not be called. So do it here
        detachLayoutManager()
        val pageTextTexture = this.pageTextTexture
        if (null != pageTextTexture) {
            pageTextTexture.recycle()
            this.pageTextTexture = null
        }

        super.onDetachFromRoot()
        edgeView.onDetachFromRoot()
    }

    var layoutMode: Int
        get() = currentLayoutMode
        set(@LayoutMode layoutMode) {
            postMethod(METHOD_SET_LAYOUT_MODE, layoutMode)
        }

    /**
     * Whether the reading position is at the very end of the gallery:
     * pager mode = the last page is the current page; scroll mode = the
     * strip is scrolled to (or past) the bottom of the last page.
     * Render-thread state; safe to call from the render thread.
     */
    val isReachEnd: Boolean
        get() {
            val layoutManager = this.layoutManager
            return layoutManager != null && layoutManager.isReachEnd
        }

    override fun requestLayout() {
        // A child's layout request only needs a refill. A resize of this
        // view itself (rotation handled in place) refills from onLayout.
        requestFill()
    }

    fun requestFill() {
        if (requestFillEnabled) {
            fillRequested = true
            if (!willFill) {
                invalidate()
            }
        }
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        // Do not pass event to component, so handle event here
        gestureRecognizer.onTouchEvent(event)
        return true
    }

    @JvmName("isFirstScroll")
    internal fun isFirstScroll(): Boolean {
        val firstScroll = this.firstScroll
        this.firstScroll = false
        return firstScroll
    }

    // Make sure method run in render thread to ensure thread safe. One overload
    // per argument shape, so a touch event posts without boxing (no vararg).
    private fun postMethod(method: Int) {
        renderCalls.post(method)
        invalidate()
    }

    private fun postMethod(method: Int, a: Int) {
        renderCalls.post(method, a)
        invalidate()
    }

    private fun postMethod(method: Int, a: Int, b: Int) {
        renderCalls.post(method, a, b)
        invalidate()
    }

    private fun postMethod(method: Int, a: Int, b: Float) {
        renderCalls.post(method, a, b)
        invalidate()
    }

    private fun postMethod(method: Int, a: Float, b: Float) {
        renderCalls.post(method, a, b)
        invalidate()
    }

    private fun postMethod(method: Int, a: Float, b: Float, c: Float) {
        renderCalls.post(method, a, b, c)
        invalidate()
    }

    @Suppress("LongParameterList") // a scroll event carries six floats
    private fun postMethod(method: Int, a: Float, b: Float, c: Float, d: Float, e: Float, f: Float) {
        renderCalls.post(method, a, b, c, d, e, f)
        invalidate()
    }

    /** A user-requested return to a saved point, including its vertical offset. */
    fun returnToPage(page: Int, fraction: Float) {
        postMethod(METHOD_RETURN_TO_PAGE, page, fraction)
    }

    fun setCurrentPage(page: Int) {
        postMethod(METHOD_SET_CURRENT_PAGE, page)
    }

    /**
     * A jump the user asked for: like [setCurrentPage], and once the pages
     * are placed [Listener.onJumpLanded] reports where it landed with
     * [landingToken] (> 0), also when the page on screen did not change (a
     * jump to a page already shown, or one the layout clamps back).
     */
    fun jumpToPage(page: Int, landingToken: Int) {
        require(landingToken > 0) { "landingToken must be positive" }
        postMethod(METHOD_JUMP_TO_PAGE, page, landingToken)
    }

    /**
     * Jump to [page] and queue an intra-page scroll restore at
     * [fraction] (0.0 ~ 1.0 of the target page's height) once that
     * page is laid out and loaded. Only meaningful in
     * `LAYOUT_TOP_TO_BOTTOM` — pager modes silently ignore the
     * fraction. Posts to the render thread.
     */
    fun setCurrentPageScrollFraction(page: Int, fraction: Float) {
        postMethod(METHOD_SET_CURRENT_PAGE_WITH_FRACTION, page, fraction)
    }

    fun pageLeft() {
        postMethod(METHOD_PAGE_LEFT)
    }

    fun pageRight() {
        postMethod(METHOD_PAGE_RIGHT)
    }

    fun setScaleMode(scaleMode: Int) {
        postMethod(METHOD_SET_SCALE_MODE, scaleMode)
    }

    fun setStartPosition(startPosition: Int) {
        postMethod(METHOD_SET_START_POSITION, startPosition)
    }

    /**
     * Unbinds the pages on screen and binds them again, so the adapter requests
     * each one anew. For a change in how pages are decoded: a page keeps the
     * image it was bound with until then. The reader lands on the current
     * page as a layout switch does: long-strip mode drops the offset within
     * the page, and a two-page spread pairs again from the page aspects.
     */
    fun reloadPages() {
        postMethod(METHOD_RELOAD_PAGES)
    }

    fun setPagerInterval(interval: Int) {
        postMethod(METHOD_SET_PAGER_INTERVAL, interval)
    }

    /**
     * Wide pages in the pager modes: [SPLIT_OFF], or [SPLIT_PORTRAIT] to read
     * a page wider than [com.lanraragi.framework.lib.image.Image.SPLIT_WIDE_ASPECT]
     * as two turns, one half each, while the view is taller than wide and no
     * spread is shown. Page indices stay the book's pages; a half turn is
     * reported by [Listener.onUpdateCurrentSplit]. Long-strip mode never splits.
     */
    fun setSplitMode(@SplitMode splitMode: Int) {
        postMethod(METHOD_SET_SPLIT_MODE, splitMode)
    }

    /**
     * Shows wide page [page] whole although split mode would split it, or
     * splits it again. The adapter keeps the choice ([Adapter.togglePageSplit]).
     * Lands on the page.
     */
    fun togglePageSplit(page: Int) {
        postMethod(METHOD_TOGGLE_PAGE_SPLIT, page)
    }

    /**
     * Turns page [page] by [delta] degrees (±90) from how it is shown, while
     * split is in effect and the adapter lets pages turn
     * ([Adapter.canRotatePages]); the adapter keeps the turn. Lands on the
     * page.
     */
    fun rotatePage(page: Int, delta: Int) {
        postMethod(METHOD_ROTATE_PAGE, page, delta)
    }

    fun setScrollInterval(interval: Int) {
        postMethod(METHOD_SET_SCROLL_INTERVAL, interval)
    }

    /**
     * Two-page spreads in the pager modes: [SPREAD_OFF], [SPREAD_LANDSCAPE]
     * (while the view is wider than tall) or [SPREAD_ALWAYS]. A spread fits
     * each page to its half and zooms both as one image; the scale mode and
     * start position apply to pages shown alone. Long-strip mode is never
     * paired.
     */
    fun setSpreadMode(@SpreadMode spreadMode: Int) {
        postMethod(METHOD_SET_SPREAD_MODE, spreadMode)
    }

    /**
     * How spreads pair: [firstPageAlone] shows the cover (and every pair
     * break) alone, [shifted] is the book's "shift pairing by one" and flips
     * that. [parity] (see [currentSpreadParity]) is the pairing the reader saw
     * last time with these two in effect, used for the next landing only;
     * [PARITY_UNKNOWN] when none is stored. Changing any of them re-pairs the
     * spread on screen around its first page.
     */
    fun setSpreadPairing(firstPageAlone: Boolean, shifted: Boolean, parity: Int) {
        // One int argument: bit 0, bit 1, then parity + 1.
        val packed = (if (firstPageAlone) 1 else 0) or (if (shifted) 2 else 0) or ((parity + 1) shl 2)
        postMethod(METHOD_SET_SPREAD_PAIRING, packed)
    }

    private fun setSpreadPairingInternal(packed: Int) {
        relayout()
        spreadPairing = packed
        pagerLayoutManager?.let(::applySpreadPairing)
    }

    private fun applySpreadPairing(manager: PagerLayoutManager) {
        val packed = spreadPairing
        manager.setSpreadPairing(packed and 1 != 0, packed and 2 != 0, (packed shr 2) - 1)
        // The parity is for one landing: a later pager starts without it.
        spreadPairing = packed and 3
    }

    override fun onSingleTapUp(x: Float, y: Float): Boolean {
        postMethod(METHOD_ON_SINGLE_TAP_UP)
        return true
    }

    override fun onSingleTapConfirmed(x: Float, y: Float): Boolean {
        postMethod(METHOD_ON_SINGLE_TAP_CONFIRMED, x, y)
        return true
    }

    override fun onDoubleTap(x: Float, y: Float): Boolean {
        postMethod(METHOD_ON_DOUBLE_TAP)
        return true
    }

    override fun onDoubleTapConfirmed(x: Float, y: Float): Boolean {
        postMethod(METHOD_ON_DOUBLE_TAP_CONFIRMED, x, y)
        return true
    }

    override fun onLongPress(x: Float, y: Float) {
        val layoutManager = this.layoutManager
        if (layoutManager != null && !layoutManager.isTapOrPressEnable) {
            return
        }

        postMethod(METHOD_ON_LONG_PRESS, x, y)
    }

    override fun onScroll(dx: Float, dy: Float, totalX: Float, totalY: Float, x: Float, y: Float): Boolean {
        postMethod(METHOD_ON_SCROLL, dx, dy, totalX, totalY, x, y)
        return true
    }

    override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
        postMethod(METHOD_ON_FLING, velocityX, velocityY)
        return true
    }

    override fun onScaleBegin(focusX: Float, focusY: Float): Boolean {
        postMethod(METHOD_ON_SCALE_BEGIN, focusX, focusY)
        return true
    }

    override fun onScale(focusX: Float, focusY: Float, scale: Float): Boolean {
        postMethod(METHOD_ON_SCALE, focusX, focusY, scale)
        return true
    }

    override fun onScaleEnd() {
        postMethod(METHOD_ON_SCALE_END)
    }

    override fun onDown(x: Float, y: Float) {
        postMethod(METHOD_ON_DOWN)
    }

    override fun onUp() {
        postMethod(METHOD_ON_UP)
    }

    override fun onPointerDown(x: Float, y: Float) {
        postMethod(METHOD_ON_POINTER_DOWN)
    }

    override fun onPointerUp() {
        postMethod(METHOD_ON_POINTER_UP)
    }

    override fun onLayout(changeSize: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        edgeView.layout(left, top, right, bottom)

        // fill() is a no-op unless a fill was requested, and nothing else
        // requests one on a resize: the layout managers would keep every
        // page at the old width (a rotation handled in place left the
        // pages in their portrait geometry, audit PERF-02).
        if (changeSize) {
            relayout()
            fillRequested = true
        }
        fill()

        if (changeSize) {
            val width = right - left
            val height = bottom - top
            leftArea.set(
                (LEFT_AREA[0] * width).toInt(), (LEFT_AREA[1] * height).toInt(),
                (LEFT_AREA[2] * width).toInt(), (LEFT_AREA[3] * height).toInt(),
            )
            rightArea.set(
                (RIGHT_AREA[0] * width).toInt(), (RIGHT_AREA[1] * height).toInt(),
                (RIGHT_AREA[2] * width).toInt(), (RIGHT_AREA[3] * height).toInt(),
            )
            menuArea.set(
                (MENU_AREA[0] * width).toInt(), (MENU_AREA[1] * height).toInt(),
                (MENU_AREA[2] * width).toInt(), (MENU_AREA[3] * height).toInt(),
            )
            sliderArea.set(
                (SLIDER_AREA[0] * width).toInt(), (SLIDER_AREA[1] * height).toInt(),
                (SLIDER_AREA[2] * width).toInt(), (SLIDER_AREA[3] * height).toInt(),
            )
        }
    }

    @RenderThread
    fun onDataChanged() {
        try {
            GalleryUtils.assertInRenderThread()
            layoutManager?.onDataChanged()
        } catch (e: AssertionError) {
            Log.e(this.javaClass.name, e.message, e)
        }
    }

    /** A page size or turn changed: the pager re-checks the turn of the slots it shows. */
    @RenderThread
    internal fun onPageSizesChanged() {
        layoutManager?.onPageSizesChanged()
    }

    /** A decode told page [index]'s size: the pager re-plans its spreads. */
    @RenderThread
    internal fun onPageAspectKnown(index: Int) {
        layoutManager?.onPageAspectKnown(index)
    }

    // The two pages of a spread share their bounds, so look for the one
    // whose error text is under the point.
    private fun findErrorPageUnder(x: Float, y: Float): GalleryPageView? {
        for (i in 0 until componentCount) {
            val view = getComponent(i)
            if (view is GalleryPageView && view.bounds().contains(x.toInt(), y.toInt()) && isErrorTextTap(view, x, y)) {
                return view
            }
        }
        return null
    }

    private fun isErrorTextTap(page: GalleryPageView, x: Float, y: Float): Boolean =
        page.index != GalleryPageView.INVALID_INDEX &&
            page.isError &&
            page.isUnderInfo(x - page.bounds().left, y - page.bounds().top)

    /** True only inside the render-thread callback of a settled, unsplit manual tap. */
    var stableMenuTap = false
        private set
    private var moving = false

    private fun onSingleTapConfirmedInternal(x: Float, y: Float) {
        val layoutManager = this.layoutManager
        if (layoutManager == null || !layoutManager.isTapOrPressEnable) {
            return
        }

        Log.d(
            "GalleryView",
            "tap: x=" + x + " y=" + y +
                " menuArea=" + menuArea + " sliderArea=" + sliderArea +
                " viewSize=" + width + "x" + height,
        )

        val page = findErrorPageUnder(x, y)
        if (page != null) {
            listener?.onTapErrorText(page.index)
        } else if (sliderArea.contains(x.toInt(), y.toInt())) {
            notifyMenuTap(layoutManager, true)
        } else if (menuArea.contains(x.toInt(), y.toInt())) {
            notifyMenuTap(layoutManager, false)
        } else if (leftArea.contains(x.toInt(), y.toInt())) {
            pageLeftInternal()
        } else if (rightArea.contains(x.toInt(), y.toInt())) {
            pageRightInternal()
        }
    }

    private fun notifyMenuTap(manager: LayoutManager, slider: Boolean) {
        val single = manager.currentHalf == HALF_WHOLE && manager.currentLastIndex == manager.getCurrentIndex()
        val idle = !moving && !gesture.blocksTaps && manager.getCurrentIndex() >= 0
        val zoomed = if (manager is ScrollLayoutManager) manager.zoomed
        else manager.findPageByIndex(manager.getCurrentIndex())?.imageView?.zoomed != false
        stableMenuTap = idle && single && !zoomed
        try {
            if (slider) listener?.onTapSliderArea() else listener?.onTapMenuArea()
        } finally {
            stableMenuTap = false
        }
    }

    private fun onDoubleTapConfirmedInternal(x: Float, y: Float) {
        if (gesture.blocksTaps) {
            return
        }

        layoutManager?.onDoubleTapConfirmed(x, y)
    }

    private fun onLongPressInternal(x: Float, y: Float) {
        if (gesture.blocksTaps) {
            return
        }

        val layoutManager = this.layoutManager ?: return

        val index = layoutManager.getIndexUnder(x, y)
        if (index == GalleryPageView.INVALID_INDEX) {
            return
        }

        listener?.onLongPressPage(index, shownOf(layoutManager, index, x, y))
    }

    /**
     * The on-screen span of page [index]'s image, or null when it has none
     * loaded. While a wide page is read in halves both halves can be attached
     * (one sliding off screen), so the one under the press ([x], [y]) wins.
     */
    @RenderThread
    private fun shownOf(layoutManager: LayoutManager, index: Int, x: Float, y: Float): PageShown? {
        val transforms = ArrayList<PageTransform>(PAGE_POOL_SPREAD)
        layoutManager.collectPageTransforms(transforms)
        val transform = transforms.firstOrNull { it.index == index && (it.clip ?: it.imageRect).contains(x, y) }
            ?: transforms.firstOrNull { it.index == index }
            ?: return null
        val rect = transform.imageRect
        return PageShown.of(
            rect.top, rect.bottom, rect.width(), height, layoutManager.splitStateOf(index),
            layoutManager.canRotatePage(index), layoutManager.rotationOfPage(index),
        )
    }

    private fun onScrollInternal(dx: Float, dy: Float, totalX: Float, totalY: Float, x: Float, y: Float) {
        val next = gesture.scrolled() ?: return
        if (gesture != next) firstScroll = true
        gesture = next

        navigate()
        layoutManager?.onScroll(dx, dy, totalX, totalY, x, y)
    }

    private fun onFlingInternal(velocityX: Float, velocityY: Float) {
        navigate()
        layoutManager?.onFling(velocityX, velocityY)
    }

    private fun onScaleBeginInternal(focusX: Float, focusY: Float) {
        onScaleInternal(focusX, focusY, 1.0f)
    }

    private fun onScaleInternal(focusX: Float, focusY: Float, scale: Float) {
        val layoutManager = this.layoutManager
        gesture = gesture.scaled(layoutManager?.canScale() ?: true) ?: return

        if (layoutManager != null) {
            layoutManager.onScale(focusX, focusY, scale)
        }
    }

    private fun onDownInternal() {
        gesture = GestureMode.Idle
        firstScroll = false
        layoutManager?.onDown()
    }

    private fun onUpInternal() {
        gesture = gesture.up()
        layoutManager?.onUp()
    }

    private fun onPointerDownInternal() {
        gesture = gesture.pointerDown(layoutManager?.canScale() == true)
    }

    private fun setLayoutModeInternal(layoutMode: Int) {
        if (currentLayoutMode == layoutMode) {
            return
        }
        relayout()
        currentLayoutMode = layoutMode

        val layoutManager = this.layoutManager ?: return

        when (currentLayoutMode) {
            LAYOUT_LEFT_TO_RIGHT -> {
                val attached = this.pagerLayoutManager
                if (attached != null && layoutManager === attached) {
                    // pagerLayoutManager already attached, just change mode
                    attached.setMode(PagerLayoutManager.MODE_LEFT_TO_RIGHT)
                } else {
                    val pagerLayoutManager = ensurePagerLayoutManager()
                    pagerLayoutManager.setMode(PagerLayoutManager.MODE_LEFT_TO_RIGHT)
                    val index = layoutManager.internalCurrentIndex
                    pagerLayoutManager.onAttach(layoutManager.onDetach())
                    pagerLayoutManager.setCurrentIndex(index)
                    this.layoutManager = pagerLayoutManager
                }
            }
            LAYOUT_RIGHT_TO_LEFT -> {
                val attached = this.pagerLayoutManager
                if (attached != null && layoutManager === attached) {
                    // pagerLayoutManager already attached, just change mode
                    attached.setMode(PagerLayoutManager.MODE_RIGHT_TO_LEFT)
                } else {
                    val pagerLayoutManager = ensurePagerLayoutManager()
                    pagerLayoutManager.setMode(PagerLayoutManager.MODE_RIGHT_TO_LEFT)
                    val index = layoutManager.internalCurrentIndex
                    pagerLayoutManager.onAttach(layoutManager.onDetach())
                    pagerLayoutManager.setCurrentIndex(index)
                    this.layoutManager = pagerLayoutManager
                }
            }
            LAYOUT_TOP_TO_BOTTOM -> {
                val scrollLayoutManager = ensureScrollLayoutManager()
                val index = layoutManager.internalCurrentIndex
                scrollLayoutManager.onAttach(layoutManager.onDetach())
                scrollLayoutManager.setCurrentIndex(index)
                this.layoutManager = scrollLayoutManager
            }
        }

        requestFill()
    }

    private fun setCurrentPageInternal(page: Int) {
        val layoutManager = this.layoutManager
        if (layoutManager != null) {
            layoutManager.setCurrentIndex(page)
        } else {
            index = page
        }
    }

    // A jump the user asked for lands on the page's first half, also when the
    // page is already on screen (setCurrentPage leaves the half alone).
    private fun jumpToPageInternal(page: Int) {
        navigate()
        val layoutManager = this.layoutManager
        if (layoutManager != null) {
            layoutManager.jumpToIndex(page)
        } else {
            index = page
        }
    }

    private fun setCurrentPageWithFractionInternal(page: Int, fraction: Float) {
        val layoutManager = this.layoutManager
        if (layoutManager != null) {
            layoutManager.setCurrentIndex(page)
            layoutManager.setStartScrollFraction(page, fraction)
        } else {
            index = page
            // No layout manager yet — fraction can't be applied. The
            // caller is responsible for invoking us again once a
            // layout manager exists (typically after onAttachToRoot).
        }
    }

    private fun pageLeftInternal() {
        navigate()
        layoutManager?.onPageLeft()
    }

    private fun pageRightInternal() {
        navigate()
        layoutManager?.onPageRight()
    }

    private fun setScaleModeInternal(scaleMode: Int) {
        relayout()
        this.scaleMode = scaleMode
        pagerLayoutManager?.setScaleMode(scaleMode)
    }

    private fun setStartPositionInternal(startPosition: Int) {
        relayout()
        this.startPosition = startPosition
        pagerLayoutManager?.setStartPosition(startPosition)
    }

    private fun reloadPagesInternal() {
        relayout()
        val layoutManager = this.layoutManager ?: return
        val index = layoutManager.internalCurrentIndex
        (layoutManager as? PagerLayoutManager)?.preserveHalf()
        val fraction = layoutManager.currentScrollFraction
        layoutManager.onAttach(layoutManager.onDetach())
        layoutManager.setCurrentIndex(index)
        if (fraction > 0f) layoutManager.setStartScrollFraction(index, fraction)
        requestFill()
    }

    @RenderThread
    @JvmName("forceFill")
    internal fun forceFill() {
        fillRequested = true
        fill()
    }

    @RenderThread
    private fun fill() {
        GalleryUtils.assertInRenderThread()

        if (!fillRequested) {
            return
        }

        // Disable request layout
        requestFillEnabled = false
        layoutManager?.onFill()
        requestFillEnabled = true
        fillRequested = false
    }

    @Suppress("CyclomaticComplexMethod") // one branch per posted method id; a table would need a lambda each
    private fun dispatchMethod() {
        val calls = renderCalls
        val count = calls.beginDrain()
        if (count == 0) {
            return
        }
        try {
            for (i in 0 until count) {
                when (calls.method(i)) {
                    METHOD_ON_SINGLE_TAP_CONFIRMED -> onSingleTapConfirmedInternal(calls.floatArg(i, 0), calls.floatArg(i, 1))
                    METHOD_ON_DOUBLE_TAP_CONFIRMED -> onDoubleTapConfirmedInternal(calls.floatArg(i, 0), calls.floatArg(i, 1))
                    METHOD_ON_LONG_PRESS -> onLongPressInternal(calls.floatArg(i, 0), calls.floatArg(i, 1))
                    METHOD_ON_SCROLL -> onScrollInternal(
                        calls.floatArg(i, 0), calls.floatArg(i, 1), calls.floatArg(i, 2),
                        calls.floatArg(i, 3), calls.floatArg(i, 4), calls.floatArg(i, 5),
                    )
                    METHOD_ON_FLING -> onFlingInternal(calls.floatArg(i, 0), calls.floatArg(i, 1))
                    METHOD_ON_SCALE_BEGIN -> onScaleBeginInternal(calls.floatArg(i, 0), calls.floatArg(i, 1))
                    METHOD_ON_SCALE -> onScaleInternal(calls.floatArg(i, 0), calls.floatArg(i, 1), calls.floatArg(i, 2))
                    METHOD_ON_DOWN -> onDownInternal()
                    METHOD_ON_UP -> onUpInternal()
                    METHOD_ON_POINTER_DOWN -> onPointerDownInternal()
                    // Posted only for the render they request: single tap up, double
                    // tap (acted on when confirmed), scale end and pointer up.
                    METHOD_ON_SINGLE_TAP_UP, METHOD_ON_DOUBLE_TAP, METHOD_ON_SCALE_END, METHOD_ON_POINTER_UP -> Unit
                    METHOD_SET_LAYOUT_MODE -> setLayoutModeInternal(calls.intArg(i, 0))
                    METHOD_SET_CURRENT_PAGE -> {
                        restoringPosition = true
                        restoredSourcePage = calls.intArg(i, 0)
                        setCurrentPageInternal(calls.intArg(i, 0))
                    }
                    METHOD_RETURN_TO_PAGE -> {
                        navigate()
                        setCurrentPageWithFractionInternal(calls.intArg(i, 0), calls.floatArg(i, 1))
                    }
                    METHOD_JUMP_TO_PAGE -> {
                        jumpToPageInternal(calls.intArg(i, 0))
                        pendingLandingToken = calls.intArg(i, 1)
                    }
                    METHOD_SET_CURRENT_PAGE_WITH_FRACTION -> {
                        restoringPosition = true
                        restoredSourcePage = calls.intArg(i, 0)
                        setCurrentPageWithFractionInternal(calls.intArg(i, 0), calls.floatArg(i, 1))
                    }
                    METHOD_PAGE_LEFT -> pageLeftInternal()
                    METHOD_PAGE_RIGHT -> pageRightInternal()
                    METHOD_SET_SCALE_MODE -> setScaleModeInternal(calls.intArg(i, 0))
                    METHOD_SET_START_POSITION -> setStartPositionInternal(calls.intArg(i, 0))
                    METHOD_ON_ATTACH_TO_ROOT -> onAttachToRootInternal()
                    METHOD_SET_PAGER_INTERVAL -> setPagerIntervalInternal(calls.intArg(i, 0))
                    METHOD_SET_SCROLL_INTERVAL -> setScrollIntervalInternal(calls.intArg(i, 0))
                    METHOD_SET_SPREAD_MODE -> setSpreadModeInternal(calls.intArg(i, 0))
                    METHOD_SET_SPREAD_PAIRING -> setSpreadPairingInternal(calls.intArg(i, 0))
                    METHOD_RELOAD_PAGES -> reloadPagesInternal()
                    METHOD_SET_SPLIT_MODE -> setSplitModeInternal(calls.intArg(i, 0))
                    METHOD_TOGGLE_PAGE_SPLIT -> {
                        relayout()
                        pagerLayoutManager?.togglePageSplit(calls.intArg(i, 0))
                    }
                    METHOD_ROTATE_PAGE -> {
                        relayout()
                        pagerLayoutManager?.rotatePage(calls.intArg(i, 0), calls.intArg(i, 1))
                    }
                }
            }
        } finally {
            calls.endDrain()
        }
    }

    override fun render(canvas: GLCanvas) {
        willFill = true
        val oldCurrentIndex = currentIndex
        val oldPosition = scrollPositionBits

        // Dispatch method
        dispatchMethod()

        val time = AnimationTime.get()
        val animatingLayoutManager = this.layoutManager
        moving = animatingLayoutManager != null && animatingLayoutManager.onUpdateAnimation(time)
        if (moving) {
            invalidate()
        }

        fill()
        willFill = false

        super.render(canvas)
        edgeView.render(canvas)

        val newCurrentIndex: Int
        val newLastIndex: Int
        val newHalf: Int
        val layoutManager = this.layoutManager
        if (layoutManager != null) {
            newCurrentIndex = layoutManager.getCurrentIndex()
            newLastIndex = layoutManager.currentLastIndex
            newHalf = layoutManager.currentHalf
            scrollPositionBits = ScrollPosition.pack(newCurrentIndex, layoutManager.currentScrollFraction)
            currentSpreadParity = layoutManager.currentSpreadParity
        } else {
            newCurrentIndex = GalleryPageView.INVALID_INDEX
            newLastIndex = GalleryPageView.INVALID_INDEX
            newHalf = HALF_WHOLE
            scrollPositionBits = ScrollPosition.pack(GalleryPageView.INVALID_INDEX, 0f)
            currentSpreadParity = PARITY_UNKNOWN
        }
        currentIndex = newCurrentIndex
        val oldLastIndex = currentLastIndex
        currentLastIndex = newLastIndex

        // First: a listener told of a jump treats the reports after it as page
        // turns. Held until a layout manager places a page (a jump posted
        // before attach lands after it).
        val landingToken = pendingLandingToken
        if (landingToken != NO_LANDING_TOKEN && newCurrentIndex != GalleryPageView.INVALID_INDEX) {
            pendingLandingToken = NO_LANDING_TOKEN
            listener?.onJumpLanded(newCurrentIndex, maxOf(newCurrentIndex, newLastIndex), landingToken)
        }
        // Before the index, so a listener never pairs a new first page with
        // the old spread's last one.
        if (spreadChanged(oldCurrentIndex, oldLastIndex, newCurrentIndex, newLastIndex) && listener != null) {
            listener.onUpdateCurrentSpread(newCurrentIndex, newLastIndex)
        }
        // Before the index too, so a listener that shows the page never shows
        // a split page reached by a turn or a jump whole first (each call may
        // reach it as its own main-thread message, with a frame drawn in
        // between). Accepted: rotating a spread into a split page reports the
        // spread's end first, so that one message shows the page whole.
        val oldHalf = currentHalf
        currentHalf = newHalf
        if (splitChanged(oldCurrentIndex, oldHalf, newCurrentIndex, newHalf) && listener != null) {
            listener.onUpdateCurrentSplit(newCurrentIndex, newHalf)
        }
        if (restoringPosition) navigation = false else restoredSourcePage = -1
        val hasPosition = oldCurrentIndex >= 0 && newCurrentIndex >= 0
        val moved = oldPosition != scrollPositionBits || oldHalf != newHalf
        if (navigation && hasPosition && moved) {
            listener?.onReadingMovement(newCurrentIndex, Float.fromBits(scrollPositionBits.toInt()), isReachEnd)
        }
        if (newCurrentIndex >= 0) hasShownPage = true
        if (oldCurrentIndex != newCurrentIndex && listener != null) {
            listener.onUpdateCurrentIndex(newCurrentIndex)
        }

        updatePageTransforms()
    }

    // A half turn, a new page shown as a half, or a half giving way to a whole page.
    private fun splitChanged(oldIndex: Int, oldHalf: Int, newIndex: Int, newHalf: Int): Boolean =
        oldHalf != newHalf || (oldIndex != newIndex && newHalf != HALF_WHOLE)

    // Only while a spread is or was on screen: single pages report the index alone.
    private fun spreadChanged(oldFirst: Int, oldLast: Int, newFirst: Int, newLast: Int): Boolean {
        val spreadShown = oldLast != oldFirst || newLast != newFirst
        return spreadShown && (oldLast != newLast || oldFirst != newFirst)
    }

    /**
     * Enable/disable the per-frame page-transform collection. Its only
     * consumer is the reader-stamps overlay (hidden by default); while the
     * overlay is invisible the per-visible-page allocations and the
     * main-thread notify per geometry change are pure waste on the render
     * hot path. Enabling requests a render so a fresh snapshot lands
     * without waiting for the next user scroll. Callable from any thread.
     */
    fun setPageTransformCollectionEnabled(enabled: Boolean) {
        if (pageTransformCollectionEnabled == enabled) {
            return
        }
        pageTransformCollectionEnabled = enabled
        if (enabled) {
            invalidate()
        }
    }

    @RenderThread
    private fun updatePageTransforms() {
        if (!pageTransformCollectionEnabled) {
            return
        }
        val layoutManager = this.layoutManager
        transformScratch.clear()
        if (layoutManager != null) {
            layoutManager.collectPageTransforms(transformScratch)
        }
        // List.equals directly, as Java did (no Intrinsics.areEqual step).
        if (transformScratch.equals(pageTransforms)) {
            return
        }
        pageTransforms = Collections.unmodifiableList(ArrayList(transformScratch))
        listener?.onPageTransformsChanged()
    }

    @RenderThread
    fun findPageByIndex(id: Int): GalleryPageView? {
        val layoutManager = this.layoutManager
        if (layoutManager != null) {
            return layoutManager.findPageByIndex(id)
        } else {
            return null
        }
    }

    /**
     * The [occurrence]-th page view (from 0) bound to page [id], current
     * slot first; null past the last. Two views show one page while a wide
     * page is read in halves.
     */
    @RenderThread
    fun findPageByIndex(id: Int, occurrence: Int): GalleryPageView? = layoutManager?.findPageByIndex(id, occurrence)

    @JvmName("obtainPage")
    internal fun obtainPage(): GalleryPageView {
        var page = galleryPageViewPool.acquire()
        if (page != null) {
            pooledPages--
        } else {
            page = GalleryPageView(
                pageTextTexture,
                progressColor, pageBackgroundColor, progressSize,
                pageMinHeight, pageInfoInterval,
            )
        }
        return page
    }

    @JvmName("releasePage")
    internal fun releasePage(page: GalleryPageView) {
        val limit = if (spreadMode == SPREAD_OFF) PAGE_POOL else PAGE_POOL_SPREAD
        if (pooledPages < limit && galleryPageViewPool.release(page)) {
            pooledPages++
        }
    }

    /**
     * Indeterminate GLProgressView
     */
    @JvmName("obtainProgress")
    internal fun obtainProgress(): GLProgressView {
        val progress: GLProgressView
        val progressCache = this.progressCache
        if (progressCache != null) {
            progress = progressCache
            this.progressCache = null
        } else {
            progress = GLProgressView()
            progress.setColor(progressColor)
            progress.setBgColor(pageBackgroundColor)
            progress.isIndeterminate = true
            progress.minimumWidth = progressSize
            progress.minimumHeight = progressSize
        }
        return progress
    }

    /**
     * @param progress Indeterminate GLProgressView
     */
    @JvmName("releaseProgress")
    internal fun releaseProgress(progress: GLProgressView) {
        progressCache = progress
    }

    @JvmName("obtainErrorView")
    internal fun obtainErrorView(): GLTextureView {
        val errorView: GLTextureView
        val errorViewCache = this.errorViewCache
        if (errorViewCache != null) {
            errorView = errorViewCache
            this.errorViewCache = null
        } else {
            errorView = GLTextureView()
        }
        return errorView
    }

    private fun unbindErrorView(errorView: GLTextureView) {
        val texture = errorView.texture
        if (texture != null) {
            errorView.texture = null
            if (texture is BasicTexture) {
                texture.recycle()
            }
        }
    }

    @JvmName("bindErrorView")
    internal fun bindErrorView(errorView: GLTextureView, error: String) {
        unbindErrorView(errorView)

        val texture = StringTexture.newInstance(error, errorTextSize.toFloat(), errorTextColor)
        errorView.texture = texture
    }

    @JvmName("releaseErrorView")
    internal fun releaseErrorView(errorView: GLTextureView) {
        unbindErrorView(errorView)
        errorViewCache = errorView
    }

    fun onTransferEnd() {
        if (listener == null) {
            return
        }
        listener.onAutoTransferDone()
    }

    abstract class Adapter {

        @JvmField
        protected var galleryView: GalleryView? = null

        @JvmName("setGalleryView")
        internal fun setGalleryView(galleryView: GalleryView) {
            this.galleryView = galleryView
        }

        fun bind(view: GalleryPageView, index: Int) {
            onBind(view, index)
            view.index = index
        }

        fun unbind(view: GalleryPageView) {
            onUnbind(view, view.index)
            view.index = GalleryPageView.INVALID_INDEX
        }

        abstract fun onBind(view: GalleryPageView, index: Int)

        abstract fun onUnbind(view: GalleryPageView, index: Int)

        /**
         * @return Null for no error
         */
        abstract fun getError(): String?

        abstract fun size(): Int

        /** Width / height of page [index] for spread pairing; [SpreadPlanner.UNKNOWN_ASPECT] when not known. */
        open fun pageAspect(index: Int): Float = SpreadPlanner.UNKNOWN_ASPECT

        /** True when spread pairing restarts at page [index]; page 0 always restarts it. */
        open fun isPairBreak(index: Int): Boolean = false

        /** True when page [index] is known to be animated; such a page is never split. */
        open fun isAnimatedPage(index: Int): Boolean = false

        /** Whether pages may be turned while split ([pageRotation], [rotatePage]). */
        open val canRotatePages: Boolean
            get() = false

        /** The turn page [index] is shown at while split ([PageRotation] degrees). Cheap, allocation-free. */
        open fun pageRotation(index: Int): Int = PageRotation.ROTATION_0

        /** True when the reader asked to see wide page [index] whole. Cheap, allocation-free. */
        open fun isUnsplitPage(index: Int): Boolean = false

        /** The reader turned page [index] by [delta] degrees (±90) from how it is shown. */
        open fun rotatePage(index: Int, delta: Int) {
            // Pages do not turn
        }

        /** The reader asked to see wide page [index] whole, or split again. */
        open fun togglePageSplit(index: Int) {
            // No page is kept whole
        }
    }

    abstract class LayoutManager(@JvmField protected val galleryView: GalleryView) {

        abstract fun onAttach(adapter: Adapter)

        abstract fun onDetach(): Adapter

        abstract fun onFill()

        abstract fun onDown()

        abstract fun onUp()

        abstract fun onDoubleTapConfirmed(x: Float, y: Float)

        abstract fun onScroll(dx: Float, dy: Float, totalX: Float, totalY: Float, x: Float, y: Float)

        abstract fun onFling(velocityX: Float, velocityY: Float)

        abstract fun canScale(): Boolean

        abstract fun onScale(focusX: Float, focusY: Float, scale: Float)

        abstract fun onUpdateAnimation(time: Long): Boolean

        abstract fun onDataChanged()

        abstract fun onPageLeft()

        abstract fun onPageRight()

        /**
         * Whether the reading position is at the very end of the gallery.
         * Pager mode: the current page is the last page. Scroll mode: the
         * strip is scrolled to (or past) the bottom of the last page.
         * Called on the render thread.
         */
        abstract val isReachEnd: Boolean

        /**
         * Collects current visible pages' image screen rects. Called on the
         * render thread after each render pass; implementations add one
         * PageTransform per attached page whose image is loaded.
         */
        abstract fun collectPageTransforms(out: MutableList<PageTransform>)

        abstract val isTapOrPressEnable: Boolean

        abstract fun findPageByIndex(index: Int): GalleryPageView?

        /** See [GalleryView.findPageByIndex]; one view per page unless pages are split. */
        open fun findPageByIndex(index: Int, occurrence: Int): GalleryPageView? =
            if (occurrence == 0) findPageByIndex(index) else null

        /** A jump the user asked for; [setCurrentIndex] unless the layout lands differently. */
        internal open fun jumpToIndex(index: Int) {
            setCurrentIndex(index)
        }

        /** Which half of the current page is shown, [HALF_WHOLE] without split pages. Cheap, every frame. */
        internal open val currentHalf: Int
            get() = HALF_WHOLE

        /** [PageShown.split] for page [index]. */
        internal open fun splitStateOf(index: Int): Int = PageShown.SPLIT_NONE

        /** [PageShown.canRotate] for page [index]. */
        internal open fun canRotatePage(index: Int): Boolean = false

        /** [PageShown.rotation] for page [index]. */
        internal open fun rotationOfPage(index: Int): Int = PageRotation.ROTATION_0

        /**
         * @return [GalleryPageView.INVALID_INDEX] for error
         */
        abstract fun getCurrentIndex(): Int

        abstract fun setCurrentIndex(index: Int)

        abstract fun getIndexUnder(x: Float, y: Float): Int

        internal abstract val internalCurrentIndex: Int

        /** The last page shown in reading order: the current index, or the second page of a spread. */
        internal open val currentLastIndex: Int
            get() = getCurrentIndex()

        /** See [GalleryView.currentSpreadParity]; -1 without spreads. Called every frame, so cheap. */
        internal open val currentSpreadParity: Int
            get() = SpreadPlanner.PARITY_UNKNOWN

        /** Page [index]'s aspect became known; only spreads care. */
        internal open fun onPageAspectKnown(index: Int) {
            // Single pages do not depend on it
        }

        /** Page sizes or turns changed; only split pages care. */
        internal open fun onPageSizesChanged() {
            // Pages shown as they are do not depend on it
        }

        /**
         * Set a pending intra-page scroll fraction (0.0 ~ 1.0) on
         * the given target page, to apply on the next successful
         * fill where that page is laid out and loaded. The page
         * index is passed explicitly because the layout manager's
         * internal index can drift away from the caller's intent
         * (fillPages sets index to the first page in pages, which
         * for backward-extended layouts is not the requested page).
         * Default no-op for layout managers that don't support
         * intra-page scrolling (e.g. pager mode).
         */
        open fun setStartScrollFraction(pageIndex: Int, fraction: Float) {
            // No-op by default
        }

        /**
         * Current intra-page scroll position as a fraction (0.0 ~
         * 1.0) of the visible page's height. Default 0 for layout
         * managers without continuous scroll.
         */
        open val currentScrollFraction: Float
            get() = 0f

        protected fun placeCenter(view: GLView) {
            val spec = GLView.MeasureSpec.makeMeasureSpec(
                GLView.LayoutParams.WRAP_CONTENT,
                GLView.LayoutParams.WRAP_CONTENT,
            )
            view.measure(spec, spec)
            val viewWidth = view.measuredWidth
            val viewHeight = view.measuredHeight
            val viewLeft = galleryView.width / 2 - viewWidth / 2
            val viewTop = galleryView.height / 2 - viewHeight / 2
            view.layout(viewLeft, viewTop, viewLeft + viewWidth, viewTop + viewHeight)
        }

        protected fun collectPageTransform(out: MutableList<PageTransform>, page: GalleryPageView?) {
            if (page == null) {
                return
            }
            val image = page.imageView
            val dst = RectF()
            if (!image.getImageRect(dst)) {
                return
            }
            // Enforced here so a future bind-order refactor can't leak index=-1 into consumers.
            val index = page.index
            if (index == GalleryPageView.INVALID_INDEX) {
                return
            }
            val imageBounds = Rect()
            if (!galleryView.getBoundsOf(image, imageBounds)) {
                return
            }
            dst.offset(imageBounds.left.toFloat(), imageBounds.top.toFloat())
            val rotation = image.pageRotation
            if (!image.isCropped) {
                out.add(PageTransform(index, dst, rotation = rotation))
                return
            }
            // A half: stamps are placed on the whole page, and drawn only
            // where this half shows it.
            val full = RectF(dst)
            image.projectToFullImage(full)
            out.add(PageTransform(index, full, dst, rotation))
        }
    }

    interface Listener {

        @RenderThread
        fun onUpdateCurrentIndex(index: Int)

        /** A navigation gesture changed the page or intra-page position. Render thread. */
        fun onReadingMovement(index: Int, fraction: Float, atEnd: Boolean) = Unit

        /**
         * The pages on screen are now [first]..[last] in reading order. Fires
         * only while a two-page spread is or was shown, just before
         * [onUpdateCurrentIndex]; single pages report the index alone.
         */
        @RenderThread
        fun onUpdateCurrentSpread(first: Int, last: Int) {
            // Only listeners that show the page range need it
        }

        /**
         * The [jumpToPage] that passed [token] has placed its pages:
         * [first]..[last] are on screen. Fires once per jump, also when the
         * page did not change, and before that frame's [onUpdateCurrentSpread],
         * [onUpdateCurrentSplit] and [onUpdateCurrentIndex].
         */
        @RenderThread
        fun onJumpLanded(first: Int, last: Int, token: Int) {
            // Only listeners that follow user jumps need it
        }

        /**
         * The current page [index] shows [half] ([HALF_FIRST] or [HALF_SECOND]
         * of a split wide page, or [HALF_WHOLE]). Fires just before
         * [onUpdateCurrentIndex] when a split page is reached or a half gives
         * way to a whole page, so [index] may be ahead of the last index
         * reported; alone on every half turn (which does not change the index).
         */
        @RenderThread
        fun onUpdateCurrentSplit(index: Int, half: Int) {
            // Only listeners that show the half need it
        }

        @RenderThread
        fun onTapSliderArea()

        @RenderThread
        fun onTapMenuArea()

        @RenderThread
        fun onTapErrorText(index: Int)

        /** [shown] is the part of the page's image on screen, null when it has none loaded. */
        @RenderThread
        fun onLongPressPage(index: Int, shown: PageShown?)

        /**
         * During gesture/fling animation this fires per rendered frame (the
         * dedup only suppresses static geometry) — consumers must stay cheap
         * and read the latest snapshot rather than doing per-event work.
         */
        @RenderThread
        fun onPageTransformsChanged()

        fun onAutoTransferDone()
    }

    companion object {
        const val LAYOUT_LEFT_TO_RIGHT = 0
        const val LAYOUT_RIGHT_TO_LEFT = 1
        const val LAYOUT_TOP_TO_BOTTOM = 2

        const val SPREAD_OFF = 0
        const val SPREAD_LANDSCAPE = 1
        const val SPREAD_ALWAYS = 2

        const val SPLIT_OFF = 0
        const val SPLIT_PORTRAIT = 1

        /** The whole page, not split. */
        const val HALF_WHOLE = 0

        /** The first half of a split page in reading order (the right one right to left). */
        const val HALF_FIRST = 1

        /** The second half of a split page in reading order. */
        const val HALF_SECOND = 2

        const val SCALE_ORIGIN = ImageView.SCALE_ORIGIN
        const val SCALE_FIT_WIDTH = ImageView.SCALE_FIT_WIDTH
        const val SCALE_FIT_HEIGHT = ImageView.SCALE_FIT_HEIGHT
        const val SCALE_FIT = ImageView.SCALE_FIT
        const val SCALE_FIXED = ImageView.SCALE_FIXED

        const val START_POSITION_TOP_LEFT = ImageView.START_POSITION_TOP_LEFT
        const val START_POSITION_TOP_RIGHT = ImageView.START_POSITION_TOP_RIGHT
        const val START_POSITION_BOTTOM_LEFT = ImageView.START_POSITION_BOTTOM_LEFT
        const val START_POSITION_BOTTOM_RIGHT = ImageView.START_POSITION_BOTTOM_RIGHT
        const val START_POSITION_CENTER = ImageView.START_POSITION_CENTER

        private val LEFT_AREA = floatArrayOf(0.0f, 0.0f, 1.0f / 3.0f, 1f)
        private val RIGHT_AREA = floatArrayOf(2.0f / 3.0f, 0.0f, 1.0f, 1f)
        private val MENU_AREA = floatArrayOf(1.0f / 3.0f, 0.0f, 2.0f / 3.0f, 1.0f / 2.0f)
        private val SLIDER_AREA = floatArrayOf(1.0f / 3.0f, 1.0f / 2.0f, 2.0f / 3.0f, 1.0f)

        private const val METHOD_ON_SINGLE_TAP_UP = 0
        private const val METHOD_ON_SINGLE_TAP_CONFIRMED = 1
        private const val METHOD_ON_DOUBLE_TAP = 2
        private const val METHOD_ON_DOUBLE_TAP_CONFIRMED = 3
        private const val METHOD_ON_LONG_PRESS = 4
        private const val METHOD_ON_SCROLL = 5
        private const val METHOD_ON_FLING = 6
        private const val METHOD_ON_SCALE_BEGIN = 7
        private const val METHOD_ON_SCALE = 8
        private const val METHOD_ON_SCALE_END = 9
        private const val METHOD_ON_DOWN = 10
        private const val METHOD_ON_UP = 11
        private const val METHOD_ON_POINTER_DOWN = 12
        private const val METHOD_ON_POINTER_UP = 13
        private const val METHOD_SET_LAYOUT_MODE = 14
        private const val METHOD_SET_CURRENT_PAGE = 15
        private const val METHOD_PAGE_LEFT = 16
        private const val METHOD_PAGE_RIGHT = 17
        private const val METHOD_SET_SCALE_MODE = 18
        private const val METHOD_SET_START_POSITION = 19
        private const val METHOD_ON_ATTACH_TO_ROOT = 20
        private const val METHOD_SET_PAGER_INTERVAL = 21
        private const val METHOD_SET_SCROLL_INTERVAL = 22
        private const val METHOD_SET_CURRENT_PAGE_WITH_FRACTION = 23
        private const val METHOD_SET_SPREAD_MODE = 24
        private const val METHOD_SET_SPREAD_PAIRING = 25
        private const val METHOD_RELOAD_PAGES = 26
        private const val METHOD_JUMP_TO_PAGE = 27
        private const val METHOD_SET_SPLIT_MODE = 28
        private const val METHOD_TOGGLE_PAGE_SPLIT = 29
        private const val METHOD_ROTATE_PAGE = 30
        private const val METHOD_RETURN_TO_PAGE = 31

        /** No jumpToPage landing is waiting to be reported. */
        private const val NO_LANDING_TOKEN = 0

        /** [currentSpreadParity] while single pages are shown; [setSpreadPairing] with no stored parity. */
        const val PARITY_UNKNOWN = SpreadPlanner.PARITY_UNKNOWN

        private const val PAGE_POOL = 5
        private const val PAGE_POOL_SPREAD = 7

        @LayoutMode
        fun sanitizeLayoutMode(layoutMode: Int): Int = when (layoutMode) {
            LAYOUT_LEFT_TO_RIGHT, LAYOUT_RIGHT_TO_LEFT, LAYOUT_TOP_TO_BOTTOM -> layoutMode
            else -> LAYOUT_LEFT_TO_RIGHT
        }

        @ScaleMode
        fun sanitizeScaleMode(scaleMode: Int): Int = when (scaleMode) {
            SCALE_ORIGIN, SCALE_FIT_WIDTH, SCALE_FIT_HEIGHT, SCALE_FIT, SCALE_FIXED -> scaleMode
            else -> SCALE_FIT
        }

        @StartPosition
        fun sanitizeStartPosition(startPosition: Int): Int = when (startPosition) {
            START_POSITION_TOP_LEFT, START_POSITION_TOP_RIGHT, START_POSITION_BOTTOM_LEFT,
            START_POSITION_BOTTOM_RIGHT, START_POSITION_CENTER -> startPosition
            else -> START_POSITION_TOP_LEFT
        }
    }
}

/**
 * The touch gesture [GalleryView] is in, one value instead of the old
 * scaling / scrolling flags, moved on the render thread by the posted
 * gesture callbacks through the steps below. A pinch owns its gesture until
 * the last finger lifts: the finger left after it does not scroll or turn the
 * page (scale end and pointer up do not end it), and it blocks double tap and
 * long press. A scroll blocks a pinch. Every down starts over at [Idle].
 */
internal enum class GestureMode {
    Idle, Scrolling, Scaling;

    /** Double tap and long press are ignored. */
    val blocksTaps: Boolean get() = this == Scaling

    /** The mode after a scroll step, or null when the step is ignored (a pinch). */
    fun scrolled(): GestureMode? = if (this == Scaling) null else Scrolling

    /** The mode after a scale step, or null when it is ignored (a scroll, or the page cannot scale). */
    fun scaled(canScale: Boolean): GestureMode? = if (this == Scrolling || !canScale) null else Scaling

    /** A second finger touched: a pinch starts unless a scroll did. */
    fun pointerDown(canScale: Boolean): GestureMode = if (this != Scrolling && canScale) Scaling else this

    /** The last finger lifted (a fling or double tap was delivered just before): the gesture is over. */
    fun up(): GestureMode = Idle
}
