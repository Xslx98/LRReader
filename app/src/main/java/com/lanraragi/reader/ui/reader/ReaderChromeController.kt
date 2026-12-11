package com.lanraragi.reader.ui.reader

import android.app.Activity
import android.content.pm.ActivityInfo
import android.content.res.Resources
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.SeekBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.updateLayoutParams
import androidx.core.view.updatePadding
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.framework.util.MathUtils
import com.lanraragi.framework.util.ViewUtils
import com.lanraragi.framework.widget.ColorView
import com.lanraragi.reader.R
import com.lanraragi.reader.settings.ReadingSettings
import com.lanraragi.reader.widget.GalleryHeader
import com.lanraragi.reader.widget.ReversibleSeekBar

/**
 * The reader window around the GL page view: fullscreen and system-bar
 * state, the header info (clock, progress, battery), the brightness mask,
 * keep-screen-on, orientation and the reader settings dialog.
 */
class ReaderChromeController(private val activity: Activity) {

    var systemUi: ImmersiveSystemUi? = null
        private set

    private var maskView: ColorView? = null
    private var clock: View? = null
    private var progress: TextView? = null
    private var battery: View? = null

    /** Translucent system bars for fullscreen reading; set before and after setContentView. */
    fun applyFullscreenWindowFlags() {
        val w = activity.window
        w.setFlags(
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION,
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION
        )
        w.setFlags(
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS,
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
        )
    }

    /**
     * recreate() keeps the window's decor view, so turning fullscreen off from
     * the reader menu inherits the immersive system UI flags and hidden
     * system bars of the instance being replaced. A fresh launch has none.
     */
    fun showSystemBarsLeftByFullscreen() {
        val w = activity.window
        w.clearFlags(
            WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION or
                WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS
        )
        @Suppress("DEPRECATION") // ImmersiveSystemUi sets these legacy flags.
        w.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_VISIBLE
        WindowCompat.getInsetsController(w, w.decorView).show(WindowInsetsCompat.Type.systemBars())
    }

    /** Immersive system UI for fullscreen reading, hidden from the start. */
    fun setUpSystemUi() {
        if (ReadingSettings.getReadingFullscreen()) {
            applyFullscreenWindowFlags()
            val helper = ImmersiveSystemUi(activity)
            systemUi = helper
            helper.hide()
        }
    }

    /** Binds the header views and the brightness mask; returns the progress text. */
    fun bindHeader(): TextView {
        maskView = ViewUtils.requireView(activity, R.id.mask) as ColorView
        val clock = ViewUtils.requireView(activity, R.id.clock)
        this.clock = clock
        val progress = ViewUtils.requireView(activity, R.id.progress) as TextView
        this.progress = progress
        val battery = ViewUtils.requireView(activity, R.id.battery)
        this.battery = battery
        clock.visibility = if (ReadingSettings.getShowClock()) View.VISIBLE else View.GONE
        progress.visibility = if (ReadingSettings.getShowProgress()) View.VISIBLE else View.GONE
        battery.visibility = if (ReadingSettings.getShowBattery()) View.VISIBLE else View.GONE
        return progress
    }

    /**
     * Wires the bottom menu — page slider and auto page-turn button — and
     * gives the page surface its TalkBack actions ([bindSurfaceActions]).
     * [progress] is the header progress text the slider updates; a drag lands
     * through [GallerySliderController.onSeek].
     */
    fun bindSlider(
        slider: GallerySliderController,
        input: GalleryInputHandler,
        progress: TextView,
    ) {
        val seekBarPanel = ViewUtils.requireView(activity, R.id.seek_bar_panel)
        val autoTransferPanel = ViewUtils.requireView(activity, R.id.auto_transfer) as ImageView
        val leftText = ViewUtils.requireView(seekBarPanel, R.id.left) as TextView
        val rightText = ViewUtils.requireView(seekBarPanel, R.id.right) as TextView
        val seekBar = ViewUtils.requireView(seekBarPanel, R.id.seek_bar) as ReversibleSeekBar

        slider.setViews(
            seekBarPanel, autoTransferPanel, leftText, rightText, seekBar, progress
        )
        slider.setBubble(ViewUtils.requireView(activity, R.id.seek_bar_bubble) as TextView)
        slider.setSystemUi(systemUi)

        input.autoTransferPanel = autoTransferPanel
        autoTransferPanel.setOnClickListener { v -> input.toggleAutoRead(v) }
        bindSurfaceActions(ViewUtils.requireView(activity, R.id.gl_root_view), input)
    }

    /**
     * Wires the top bar into the menu [slider] shows and hides; it shows
     * [title] and follows the slider's page. [spreadShown] says, each time
     * the menu opens, whether to offer the shift.
     */
    fun bindTopBar(
        slider: GallerySliderController,
        callback: ReaderTopBar.Callback,
        title: CharSequence?,
        memberTitleAt: (Int) -> String?,
        spreadShown: () -> Boolean,
    ) {
        val root = ViewUtils.requireView(activity, R.id.reader_top_bar)
        val topBar = ReaderTopBar(root, callback, memberTitleAt)
        topBar.setTitle(title)
        slider.setTopBar(root)
        followPage(slider, ViewUtils.requireView(activity, R.id.gl_root_view), topBar::setPage)
        // The menu brings back the system status bar, which would sit on top
        // of the reader's own clock and battery; the top bar shows the page.
        val header = ViewUtils.requireView(activity, R.id.gallery_header)
        slider.onMenuVisibilityChanged = { shown ->
            if (shown) topBar.setShiftShown(spreadShown())
            header.animate().cancel()
            header.animate()
                .alpha(if (shown) 0f else 1f)
                .setDuration(HEADER_FADE_DURATION)
                .start()
        }
    }

    /**
     * Keep-screen-on, orientation, brightness and the display cutout, from the saved settings.
     *
     * @param guide the first-run tap-zone guide when it is shown; it frames the page area like the pages do.
     */
    fun applyInitialWindowSettings(guide: View?) {
        setKeepScreenOn(ReadingSettings.getKeepScreenOn())
        activity.requestedOrientation = resolveOrientation(ReadingSettings.getScreenRotation())
        setScreenLightness(
            ReadingSettings.getCustomScreenLightness(),
            ReadingSettings.getScreenLightness()
        )
        activity.window.attributes.layoutInDisplayCutoutMode =
            WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES

        // Fixed for this instance: changing it recreates the reader.
        val fullscreen = ReadingSettings.getReadingFullscreen()
        bindHeaderInsets(activity.findViewById(R.id.gallery_header), fullscreen)
        bindPageAreaInsets(
            ViewUtils.requireView(activity, R.id.gl_root_view),
            listOfNotNull(ViewUtils.requireView(activity, R.id.stamp_overlay), guide),
            fullscreen,
        )
    }

    fun applySystemUiState(showSystemUi: Boolean) {
        val uiHelper = systemUi ?: return
        if (showSystemUi) {
            uiHelper.show()
        } else {
            uiHelper.hide()
        }
    }

    /** The window side of a settings-dialog change. */
    @Suppress("LongParameterList")
    fun applySettings(
        screenRotation: Int, keepScreenOn: Boolean,
        showClock: Boolean, showProgress: Boolean, showBattery: Boolean,
    ) {
        activity.requestedOrientation = resolveOrientation(screenRotation)
        setKeepScreenOn(keepScreenOn)
        clock?.visibility = if (showClock) View.VISIBLE else View.GONE
        progress?.visibility = if (showProgress) View.VISIBLE else View.GONE
        battery?.visibility = if (showBattery) View.VISIBLE else View.GONE
    }

    fun setScreenLightness(enable: Boolean, lightness: Int) {
        val maskView = maskView ?: return
        val w = activity.window
        val lp = w.attributes
        if (enable) {
            val clampedLightness = MathUtils.clamp(lightness, 0, 200)
            if (clampedLightness > 100) {
                maskView.color = 0
                lp.screenBrightness = Math.max((clampedLightness - 100) / 100.0f, 0.01f)
            } else {
                maskView.color = MathUtils.lerp(0xde, 0x00, clampedLightness / 100.0f) shl 24
                lp.screenBrightness = 0.01f
            }
        } else {
            maskView.color = 0
            lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
        w.attributes = lp
    }

    /** The reader settings dialog; the lightness slider previews live. */
    fun showSettingsDialog(
        callback: GalleryMenuHelper.SettingsCallback,
        decorate: (AlertDialog) -> Unit,
    ) {
        val builder = AlertDialog.Builder(activity)
        val helper = GalleryMenuHelper(
            builder.context,
            callback,
            object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                    if (fromUser) {
                        setScreenLightness(true, progress)
                    }
                }
                override fun onStartTrackingTouch(seekBar: SeekBar) = Unit
                override fun onStopTrackingTouch(seekBar: SeekBar) = Unit
            }
        )
        val dialog = builder.setTitle(R.string.gallery_menu_title)
            .setView(helper.view)
            .show()
        decorate(dialog)
    }

    fun clear() {
        systemUi = null
        maskView = null
        clock = null
        progress = null
        battery = null
    }

    private fun setKeepScreenOn(keepScreenOn: Boolean) {
        if (keepScreenOn) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    companion object {
        /** Matches the menu's slide-in timing. */
        private const val HEADER_FADE_DURATION = 150L

        /**
         * Gives the GL page surface, which exposes no nodes, TalkBack actions
         * for the page keys and the menu key: the page turns follow the
         * reading direction because they are the keys' own calls.
         */
        internal fun bindSurfaceActions(surface: View, input: GalleryInputHandler) {
            surface.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            val res = surface.resources
            ViewCompat.addAccessibilityAction(surface, res.getString(R.string.spen_next_page)) { _, _ ->
                input.pageNext()
                true
            }
            ViewCompat.addAccessibilityAction(surface, res.getString(R.string.spen_previous_page)) { _, _ ->
                input.pagePrevious()
                true
            }
            ViewCompat.addAccessibilityAction(surface, res.getString(R.string.cd_toggle_reader_menu)) { _, _ ->
                input.toggleMenu()
                true
            }
        }

        /**
         * Shows the slider's page now and on every change: through
         * [showPage] (the top bar) and as [surface]'s description, since
         * the GL surface draws the pages but has no nodes for TalkBack.
         */
        internal fun followPage(
            slider: GallerySliderController,
            surface: View,
            showPage: (index: Int, last: Int, size: Int, half: Int) -> Unit,
        ) {
            val update = { index: Int, last: Int, size: Int, half: Int ->
                showPage(index, last, size, half)
                surface.contentDescription = pageDescription(surface.resources, index, last, size, half)
            }
            update(slider.currentIndex, slider.currentIndex, slider.size, slider.currentHalf)
            slider.onPageChanged = update
        }

        /**
         * "Page 3 of 20", "Pages 3 to 4 of 20" for a spread, or "Page 3, part
         * 1 of 2, of 20" for a half of a split page; null before the size is known.
         */
        internal fun pageDescription(
            res: Resources, index: Int, last: Int, size: Int, half: Int = GalleryView.HALF_WHOLE,
        ): String? = when {
            size <= 0 || index < 0 -> null
            last > index -> res.getString(R.string.cd_reader_pages, index + 1, last + 1, size)
            half != GalleryView.HALF_WHOLE -> res.getString(R.string.cd_reader_page_part, index + 1, half, size)
            else -> res.getString(R.string.cd_reader_page, index + 1, size)
        }

        /**
         * How far the header moves down. Fullscreen hides the status bar while
         * the header shows (the menu fades the header out when it brings the
         * bar back), so none. Otherwise the window still lays out behind the
         * bars (edge-to-edge is enforced from targetSdk 35), and the header
         * clears the status bar and a cutout in it.
         */
        private fun headerTopInset(fullscreen: Boolean, insets: WindowInsetsCompat): Int =
            if (fullscreen) {
                0
            } else {
                insets.getInsets(
                    WindowInsetsCompat.Type.statusBars() or WindowInsetsCompat.Type.displayCutout()
                ).top
            }

        /**
         * Unless [fullscreen], insets the page area by the system bars and the
         * display cutout, so pages are not drawn behind the bars that stay up.
         * [framed] views get the same frame: the stamp overlay draws in
         * [pageView]'s coordinates, and the first-run guide shows the tap
         * zones, which [pageView] computes from its own size.
         */
        internal fun bindPageAreaInsets(pageView: View, framed: List<View>, fullscreen: Boolean) {
            if (fullscreen) return
            ViewCompat.setOnApplyWindowInsetsListener(pageView) { _, insets ->
                val bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
                )
                for (view in listOf(pageView) + framed) {
                    view.updateLayoutParams<ViewGroup.MarginLayoutParams> {
                        setMargins(bars.left, bars.top, bars.right, bars.bottom)
                    }
                }
                insets
            }
        }

        /** Keeps [header] off the display cutout and, unless [fullscreen], below the status bar. */
        internal fun bindHeaderInsets(header: GalleryHeader, fullscreen: Boolean) {
            header.setOnApplyWindowInsetsListener { _, insets ->
                header.setDisplayCutout(insets.displayCutout)
                val compat = WindowInsetsCompat.toWindowInsetsCompat(insets, header)
                header.updatePadding(top = headerTopInset(fullscreen, compat))
                insets
            }
        }

        @JvmStatic
        fun resolveOrientation(screenRotation: Int): Int = when (screenRotation) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            3 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
            else -> ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }
}
