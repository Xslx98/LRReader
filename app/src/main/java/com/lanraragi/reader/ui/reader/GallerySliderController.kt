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

package com.lanraragi.reader.ui.reader

import android.animation.Animator
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.annotation.SuppressLint
import android.view.View
import androidx.core.view.isVisible
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import com.lanraragi.reader.widget.ReversibleSeekBar
import com.lanraragi.framework.lib.glgallery.GalleryView
import android.os.Handler
import android.os.Looper
import com.lanraragi.framework.util.AnimationUtils
import android.animation.AnimatorListenerAdapter

/**
 * Controls the reader menu — the top bar, the page seek bar panel and the
 * auto-transfer button — with its show/hide animations, plus the progress
 * text updates.
 * Extracted from GalleryActivity to reduce its responsibility scope.
 */
class GallerySliderController : SeekBar.OnSeekBarChangeListener {

    private val mainHandler = Handler(Looper.getMainLooper())

    companion object {
        private const val SLIDER_ANIMATION_DURING = 150L
        private const val HIDE_SLIDER_DELAY = 3000L

        /**
         * Left offset of a [bubbleWidth]-wide bubble centred on [thumbCenter],
         * kept inside a [rowWidth]-wide row.
         */
        @JvmStatic
        fun bubbleOffset(thumbCenter: Float, bubbleWidth: Int, rowWidth: Int): Float {
            val max = (rowWidth - bubbleWidth).coerceAtLeast(0).toFloat()
            return (thumbCenter - bubbleWidth / 2f).coerceIn(0f, max)
        }
    }

    private var mSeekBarPanel: View? = null
    private var mAutoTransferPanel: ImageView? = null
    private var mLeftText: TextView? = null
    private var mRightText: TextView? = null
    private var mSeekBar: ReversibleSeekBar? = null
    private var mProgress: TextView? = null
    private var mSystemUi: ImmersiveSystemUi? = null

    private var mTopBar: View? = null
    private var mBubble: TextView? = null
    private var mTracking = false
    private val mLocation = IntArray(2)

    /** Running show/hide animators, one per menu panel. */
    private val mPanelAnimators = HashMap<View, ObjectAnimator>()

    /** Whether the menu (top bar, slider and auto-turn button) is shown or showing. */
    var isMenuShown: Boolean = false
        private set

    /** Told when the menu starts showing (true) or hiding (false). */
    var onMenuVisibilityChanged: ((Boolean) -> Unit)? = null

    /** Told the 0-indexed page a slider drag let go on, when it is not the current one. */
    var onSeek: ((Int) -> Unit)? = null

    /** Told when a slider drag starts (true) and ends (false). */
    var onTrackingChanged: ((Boolean) -> Unit)? = null

    /**
     * Told the current 0-indexed page, the last page on screen (the second
     * page of a two-page spread, else the same page), the page count and the
     * half on screen whenever any of them changes: once per change, though a
     * turn reaches this controller as two reports (a split page's half or a
     * spread, then the index). A listener set later is not told the current
     * page; ReaderChromeController.followPage shows it itself.
     */
    var onPageChanged: ((index: Int, last: Int, size: Int, half: Int) -> Unit)? = null

    // What onPageChanged was last told; MIN_VALUE before it was told anything.
    private var toldIndex = Int.MIN_VALUE
    private var toldLast = Int.MIN_VALUE
    private var toldSize = Int.MIN_VALUE
    private var toldHalf = Int.MIN_VALUE

    var layoutMode: Int = 0
        set(value) {
            field = value
            updateSlider()
        }

    var size: Int = 0
        set(value) {
            field = value
            updateSlider()
            updateProgress()
        }

    var currentIndex: Int
        get() = shownIndex
        set(value) {
            if (value != shownIndex) {
                moveTo(value)
                // A split page reports its half just before its index
                // (setShownHalf), so this changes nothing for it.
                currentHalf = GalleryView.HALF_WHOLE
            }
            updateSlider()
            updateProgress()
        }

    // Backs currentIndex; moveTo is the one place it changes.
    private var shownIndex: Int = 0

    private fun moveTo(index: Int) {
        shownIndex = index
        lastIndex = index
    }

    /** The last page on screen; past [currentIndex] only while a spread shows two pages. */
    private var lastIndex: Int = 0

    /**
     * The last page on screen in reading order: [currentIndex], or a spread's
     * second page. The chapter list marks the chapter holding it, so a
     * chapter that starts on the second page of a spread is the
     * current one (pairs never span tank members, see TankGalleryProvider.isPairBreak).
     */
    val lastShownIndex: Int
        get() = maxOf(lastIndex, currentIndex)

    /**
     * The half of a wide page read as two halves on screen:
     * [GalleryView.HALF_FIRST] or [GalleryView.HALF_SECOND] in reading order,
     * else [GalleryView.HALF_WHOLE].
     */
    var currentHalf: Int = GalleryView.HALF_WHOLE
        private set

    /**
     * GalleryView reported [half] of page [index] on screen. It reports a new
     * page's half just before the page itself, so this adopts [index] (as
     * [setShownPages] does) and the label shows the page with its half at
     * once, never whole first.
     */
    fun setShownHalf(index: Int, half: Int) {
        if (index == shownIndex && half == currentHalf) return
        if (index != shownIndex) {
            moveTo(index)
            updateSlider()
        }
        currentHalf = half
        updateProgress()
    }

    /** A two-page spread (or a page alone after one) shows [first]..[last]. */
    fun setShownPages(first: Int, last: Int) {
        // Both pages before one report, never the first page alone on the way.
        if (first != shownIndex) {
            moveTo(first)
            currentHalf = GalleryView.HALF_WHOLE
        }
        lastIndex = last
        // A spread never shows a half (a split page turning into a spread
        // on the same first page).
        if (last > first) currentHalf = GalleryView.HALF_WHOLE
        updateSlider()
        updateProgress()
    }

    var isShowSystemUi: Boolean = false

    private val mUpdateSliderListener = android.animation.ValueAnimator.AnimatorUpdateListener {
        mSeekBarPanel?.requestLayout()
        mAutoTransferPanel?.requestLayout()
    }

    private val mHideSliderRunnable = Runnable { hideMenu() }

    fun setViews(
        seekBarPanel: View?,
        autoTransferPanel: ImageView?,
        leftText: TextView?,
        rightText: TextView?,
        seekBar: ReversibleSeekBar?,
        progress: TextView?
    ) {
        mSeekBarPanel = seekBarPanel
        mAutoTransferPanel = autoTransferPanel
        mLeftText = leftText
        mRightText = rightText
        mSeekBar = seekBar
        mProgress = progress
        mSeekBar?.setOnSeekBarChangeListener(this)
    }

    /** The reader top bar, shown and hidden with the slider. */
    fun setTopBar(topBar: View?) {
        mTopBar = topBar
    }

    /** The page bubble shown over the thumb while the slider is dragged. */
    fun setBubble(bubble: TextView?) {
        mBubble = bubble
    }

    fun setSystemUi(systemUi: ImmersiveSystemUi?) {
        mSystemUi = systemUi
    }

    @SuppressLint("SetTextI18n")
    fun updateProgress() {
        val last = lastShownIndex
        val listener = onPageChanged
        val samePages = currentIndex == toldIndex && last == toldLast
        val sameCountAndHalf = size == toldSize && currentHalf == toldHalf
        if (listener != null && !(samePages && sameCountAndHalf)) {
            toldIndex = currentIndex
            toldLast = last
            toldSize = size
            toldHalf = currentHalf
            listener(currentIndex, last, size, currentHalf)
        }
        val progress = mProgress ?: return
        if (size <= 0 || currentIndex < 0) {
            progress.text = null
        } else if (last > currentIndex) {
            progress.text = "${currentIndex + 1}-${last + 1}/$size"
        } else if (currentHalf != GalleryView.HALF_WHOLE) {
            progress.text = "${currentIndex + 1}/$size · $currentHalf/2"
        } else {
            progress.text = "${currentIndex + 1}/$size"
        }
    }

    @SuppressLint("SetTextI18n")
    fun updateSlider() {
        val seekBar = mSeekBar ?: return
        val rightText = mRightText ?: return
        val leftText = mLeftText ?: return
        if (size <= 0 || currentIndex < 0) return

        val start: TextView
        val end: TextView
        if (layoutMode == GalleryView.LAYOUT_RIGHT_TO_LEFT) {
            start = rightText
            end = leftText
            seekBar.setReverse(true)
        } else {
            start = leftText
            end = rightText
            seekBar.setReverse(false)
        }
        // Fixed ends: the first page at the start of the reading direction,
        // the page count at its end. The bubble shows the dragged-to page.
        start.text = "1"
        end.text = size.toString()
        seekBar.max = size - 1
        seekBar.progress = currentIndex
    }

    // --- SeekBar.OnSeekBarChangeListener ---

    override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
        if (mTracking) showBubble(seekBar, progress)
    }

    override fun onStartTrackingTouch(seekBar: SeekBar) {
        mainHandler.removeCallbacks(mHideSliderRunnable)
        mTracking = true
        onTrackingChanged?.invoke(true)
        showBubble(seekBar, seekBar.progress)
    }

    override fun onStopTrackingTouch(seekBar: SeekBar) {
        mTracking = false
        mBubble?.visibility = View.INVISIBLE
        mainHandler.postDelayed(mHideSliderRunnable, HIDE_SLIDER_DELAY)
        val progress = seekBar.progress
        if (progress != currentIndex) onSeek?.invoke(progress)
        onTrackingChanged?.invoke(false)
    }

    /** Puts the 1-indexed [progress] page in the bubble, centred over the thumb. */
    private fun showBubble(seekBar: SeekBar, progress: Int) {
        val bubble = mBubble ?: return
        val row = bubble.parent as? View ?: return
        val thumb = seekBar.thumb ?: return
        bubble.text = (progress + 1).toString()
        bubble.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED)
        // ReversibleSeekBar mirrors its drawing, not its thumb bounds.
        var thumbX = seekBar.paddingLeft - seekBar.thumbOffset + thumb.bounds.exactCenterX()
        if (layoutMode == GalleryView.LAYOUT_RIGHT_TO_LEFT) thumbX = seekBar.width - thumbX
        seekBar.getLocationInWindow(mLocation)
        val seekBarX = mLocation[0]
        row.getLocationInWindow(mLocation)
        bubble.translationX = bubbleOffset(
            thumbCenter = seekBarX - mLocation[0] + thumbX,
            bubbleWidth = bubble.measuredWidth,
            rowWidth = row.width,
        )
        bubble.visibility = View.VISIBLE
    }

    // --- Show/hide the menu: top bar, slider panel and auto-turn button ---

    fun toggleMenu() {
        if (isMenuShown) hideMenu() else showMenu()
    }

    fun showMenu() {
        if (mSeekBarPanel == null || mAutoTransferPanel == null) return
        if (size <= 0 || currentIndex < 0) return
        mainHandler.removeCallbacks(mHideSliderRunnable)
        if (!isMenuShown) {
            isMenuShown = true
            menuPanels().forEach { animatePanel(it, show = true) }
            mSystemUi?.let {
                it.show()
                isShowSystemUi = true
            }
            onMenuVisibilityChanged?.invoke(true)
        }
        mainHandler.postDelayed(mHideSliderRunnable, HIDE_SLIDER_DELAY)
    }

    fun hideMenu() {
        mainHandler.removeCallbacks(mHideSliderRunnable)
        if (!isMenuShown) return
        isMenuShown = false
        menuPanels().forEach { animatePanel(it, show = false) }
        mSystemUi?.let {
            it.hide()
            isShowSystemUi = false
        }
        onMenuVisibilityChanged?.invoke(false)
    }

    /** Keeps the menu up until [resumeAutoHide], e.g. while a popup from it is open. */
    fun holdAutoHide() {
        mainHandler.removeCallbacks(mHideSliderRunnable)
    }

    fun resumeAutoHide() {
        mainHandler.removeCallbacks(mHideSliderRunnable)
        if (isMenuShown) mainHandler.postDelayed(mHideSliderRunnable, HIDE_SLIDER_DELAY)
    }

    private fun menuPanels(): List<View> = listOfNotNull(mTopBar, mSeekBarPanel, mAutoTransferPanel)

    /**
     * Slides [panel] in from (or out to) its own edge while fading it. A
     * reversal mid-animation starts from where the panel is now.
     */
    private fun animatePanel(panel: View, show: Boolean) {
        mPanelAnimators.remove(panel)?.cancel()
        val property = if (panel === mAutoTransferPanel) View.TRANSLATION_X else View.TRANSLATION_Y
        val hiddenOffset = when {
            panel === mAutoTransferPanel -> panel.width.toFloat()
            panel === mTopBar -> -panel.height.toFloat()
            else -> panel.height.toFloat()
        }
        if (show && !panel.isVisible) {
            property.set(panel, hiddenOffset)
            panel.alpha = 0f
        }
        panel.visibility = View.VISIBLE

        val animator = ObjectAnimator.ofPropertyValuesHolder(
            panel,
            PropertyValuesHolder.ofFloat(property, if (show) 0f else hiddenOffset),
            PropertyValuesHolder.ofFloat(View.ALPHA, if (show) 1f else 0f),
        )
        animator.duration = SLIDER_ANIMATION_DURING
        animator.interpolator = if (show) {
            AnimationUtils.FAST_SLOW_INTERPOLATOR
        } else {
            AnimationUtils.SLOW_FAST_INTERPOLATOR
        }
        if (panel !== mTopBar) animator.addUpdateListener(mUpdateSliderListener)
        animator.addListener(object : AnimatorListenerAdapter() {
            private var canceled = false

            override fun onAnimationCancel(animation: Animator) {
                canceled = true
            }

            override fun onAnimationEnd(animation: Animator) {
                if (mPanelAnimators[panel] === animation) mPanelAnimators.remove(panel)
                if (!show && !canceled) panel.visibility = View.INVISIBLE
            }
        })
        mPanelAnimators[panel] = animator
        animator.start()
    }

    /** Remove pending hide-slider callbacks. Call from Activity.onDestroy(). */
    fun removeCallbacks() {
        mainHandler.removeCallbacks(mHideSliderRunnable)
    }

    /** Release view references. Call from Activity.onDestroy(). */
    fun destroy() {
        removeCallbacks()
        mPanelAnimators.values.toList().forEach { it.cancel() }
        mTopBar = null
        mBubble = null
        mSeekBarPanel = null
        mAutoTransferPanel = null
        mLeftText = null
        mRightText = null
        mSeekBar = null
        mProgress = null
    }
}
