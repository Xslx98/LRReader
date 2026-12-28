package com.lanraragi.reader.settings

import android.content.SharedPreferences
import com.lanraragi.reader.Settings
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.framework.lib.image.PageFit

/**
 * Reading-related settings extracted from Settings.java.
 * Covers screen rotation, reading direction, page scaling, brightness, overlays, etc.
 *
 * High-frequency settings (queried every frame at 60FPS during gallery reading)
 * are cached in @Volatile fields and kept in sync via OnSharedPreferenceChangeListener.
 *
 * Callers should migrate from Settings.getXxx() to ReadingSettings.xxx over time.
 */
object ReadingSettings {

    // --- Screen Rotation ---
    const val KEY_SCREEN_ROTATION = "screen_rotation"
    private const val DEFAULT_SCREEN_ROTATION = 0

    @JvmStatic
    fun getScreenRotation(): Int = Settings.getIntFromStr(KEY_SCREEN_ROTATION, DEFAULT_SCREEN_ROTATION)

    @JvmStatic
    fun putScreenRotation(value: Int) = Settings.putIntToStr(KEY_SCREEN_ROTATION, value)

    // --- Reading Direction (hot-path, cached) ---
    const val KEY_READING_DIRECTION = "reading_direction"
    private val DEFAULT_READING_DIRECTION = GalleryView.LAYOUT_RIGHT_TO_LEFT

    @Volatile
    private var cachedReadingDirection: Int = DEFAULT_READING_DIRECTION

    @JvmStatic
    @GalleryView.LayoutMode
    fun getReadingDirection(): Int = cachedReadingDirection

    @JvmStatic
    fun autoDirection() = Settings.getBoolean("direction_enabled", false)

    internal fun directionMapping(): com.lanraragi.reader.reading.ComicDirection {
        val legacy = getReadingDirection()
        return com.lanraragi.reader.reading.ComicDirection(
            autoDirection(), legacy,
            Settings.getInt("direction_ordinary", legacy), Settings.getInt("direction_strip", 2),
            Settings.getInt("direction_fallback", -1).takeIf { it in 0..2 },
        )
    }

    @JvmStatic
    fun putReadingDirection(value: Int) {
        Settings.putIntToStr(KEY_READING_DIRECTION, value)
        cachedReadingDirection = GalleryView.sanitizeLayoutMode(value)
    }

    // --- Page Scaling (hot-path, cached) ---
    const val KEY_PAGE_SCALING = "page_scaling"
    private val DEFAULT_PAGE_SCALING = GalleryView.SCALE_FIT

    @Volatile
    private var cachedPageScaling: Int = DEFAULT_PAGE_SCALING

    @JvmStatic
    @GalleryView.ScaleMode
    fun getPageScaling(): Int = cachedPageScaling

    @JvmStatic
    fun putPageScaling(value: Int) {
        Settings.putIntToStr(KEY_PAGE_SCALING, value)
        cachedPageScaling = GalleryView.sanitizeScaleMode(value)
    }

    // --- Start Position (hot-path, cached) ---
    const val KEY_START_POSITION = "start_position"
    private val DEFAULT_START_POSITION = GalleryView.START_POSITION_TOP_RIGHT

    @Volatile
    private var cachedStartPosition: Int = DEFAULT_START_POSITION

    @JvmStatic
    @GalleryView.StartPosition
    fun getStartPosition(): Int = cachedStartPosition

    @JvmStatic
    fun putStartPosition(value: Int) {
        Settings.putIntToStr(KEY_START_POSITION, value)
        cachedStartPosition = GalleryView.sanitizeStartPosition(value)
    }

    // --- Two-page reading (read when the reader opens and when settings apply) ---
    const val KEY_SPREAD_READING = "spread_reading"
    const val KEY_SPREAD_FIRST_PAGE_ALONE = "spread_first_page_alone"

    /** [GalleryView.SPREAD_OFF] (the default), [GalleryView.SPREAD_LANDSCAPE] or [GalleryView.SPREAD_ALWAYS]. */
    @JvmStatic
    @GalleryView.SpreadMode
    fun getSpreadReading(): Int = cachedSpreadReading

    @JvmStatic
    fun putSpreadReading(value: Int) {
        Settings.putIntToStr(KEY_SPREAD_READING, value)
        cachedSpreadReading = sanitizeSpread(value)
    }

    // Read on decode threads by isSplitWideEffective.
    @Volatile
    private var cachedSpreadReading: Int = GalleryView.SPREAD_OFF

    private fun readSpreadReading(): Int =
        sanitizeSpread(Settings.getIntFromStr(KEY_SPREAD_READING, GalleryView.SPREAD_OFF))

    private fun sanitizeSpread(mode: Int): Int = when (mode) {
        GalleryView.SPREAD_LANDSCAPE, GalleryView.SPREAD_ALWAYS -> mode
        else -> GalleryView.SPREAD_OFF
    }

    @JvmStatic
    fun getSpreadFirstPageAlone(): Boolean = Settings.getBoolean(KEY_SPREAD_FIRST_PAGE_ALONE, true)

    @JvmStatic
    fun putSpreadFirstPageAlone(value: Boolean) = Settings.putBoolean(KEY_SPREAD_FIRST_PAGE_ALONE, value)

    // --- Split wide pages in portrait (read per decode, cached) ---
    const val KEY_SPLIT_WIDE_PAGES = "split_wide_pages"
    private const val DEFAULT_SPLIT_WIDE_PAGES = false

    @Volatile
    private var cachedSplitWidePages: Boolean = DEFAULT_SPLIT_WIDE_PAGES

    /** The setting: read a two-page scan as two halves while the reader is in portrait. */
    @JvmStatic
    fun getSplitWidePages(): Boolean = cachedSplitWidePages

    @JvmStatic
    fun putSplitWidePages(value: Boolean) {
        Settings.putBoolean(KEY_SPLIT_WIDE_PAGES, value)
        cachedSplitWidePages = value
    }

    const val KEY_STRAIGHTEN_SIDEWAYS = "straighten_sideways_spreads"
    private const val DEFAULT_STRAIGHTEN_SIDEWAYS = true

    @Volatile
    private var cachedStraightenSideways: Boolean = DEFAULT_STRAIGHTEN_SIDEWAYS

    /**
     * The setting under split wide pages: turn a two-page spread stored
     * sideways upright before splitting it (owner ruling D3: on by default).
     * Acts only while split is in effect.
     */
    @JvmStatic
    fun getStraightenSideways(): Boolean = cachedStraightenSideways

    @JvmStatic
    fun putStraightenSideways(value: Boolean) {
        Settings.putBoolean(KEY_STRAIGHTEN_SIDEWAYS, value)
        cachedStraightenSideways = value
    }

    /**
     * Whether the reader may split wide pages at all: the setting, in a pager
     * layout (the long strip shows pages whole), with spreads not shown
     * always. Decodes sample for the half-page fit while this holds.
     */
    @JvmStatic
    fun isSplitWideEffective(): Boolean =
        cachedSplitWidePages && splitWideAllowed(cachedReadingDirection, getSpreadReading())

    /**
     * Whether wide pages can split at all under [readingDirection] and
     * [spreadReading]: not in the long strip (pages show whole) nor with
     * spreads always on. The reader menu disables its switch by this too.
     */
    @JvmStatic
    fun splitWideAllowed(readingDirection: Int, spreadReading: Int): Boolean =
        readingDirection != GalleryView.LAYOUT_TOP_TO_BOTTOM && spreadReading != GalleryView.SPREAD_ALWAYS

    // --- Page Turn Transfer Time ---
    const val KEY_START_TRANSFER_TIME = "start_transfer_time"
    private const val DEFAULT_START_TRANSFER_TIME = 2

    @JvmStatic
    fun getStartTransferTime(): Int = Settings.getInt(KEY_START_TRANSFER_TIME, DEFAULT_START_TRANSFER_TIME)

    @JvmStatic
    fun putStartTransferTime(value: Int) = Settings.putInt(KEY_START_TRANSFER_TIME, value)

    // --- Keep Screen On (hot-path, cached) ---
    const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
    private const val DEFAULT_KEEP_SCREEN_ON = false

    @Volatile
    private var cachedKeepScreenOn: Boolean = DEFAULT_KEEP_SCREEN_ON

    @JvmStatic
    fun getKeepScreenOn(): Boolean = cachedKeepScreenOn

    @JvmStatic
    fun putKeepScreenOn(value: Boolean) {
        Settings.putBoolean(KEY_KEEP_SCREEN_ON, value)
        cachedKeepScreenOn = value
    }

    // --- Reader Continuation (end-of-book next-archive panel) ---
    const val KEY_READER_CONTINUATION = "reader_continuation"
    private const val DEFAULT_READER_CONTINUATION = true

    @Volatile
    private var cachedReaderContinuation: Boolean = DEFAULT_READER_CONTINUATION

    @JvmStatic
    fun getReaderContinuation(): Boolean = cachedReaderContinuation

    @JvmStatic
    fun putReaderContinuation(value: Boolean) {
        Settings.putBoolean(KEY_READER_CONTINUATION, value)
        cachedReaderContinuation = value
    }

    // --- Reader Continuation Swipe-through (jump directly instead of panel) ---
    const val KEY_READER_CONTINUATION_SWIPE = "reader_continuation_swipe"
    private const val DEFAULT_READER_CONTINUATION_SWIPE = false

    @Volatile
    private var cachedReaderContinuationSwipe: Boolean = DEFAULT_READER_CONTINUATION_SWIPE

    @JvmStatic
    fun getReaderContinuationSwipe(): Boolean = cachedReaderContinuationSwipe

    @JvmStatic
    fun putReaderContinuationSwipe(value: Boolean) {
        Settings.putBoolean(KEY_READER_CONTINUATION_SWIPE, value)
        cachedReaderContinuationSwipe = value
    }

    // --- Reader Stamps (LANraragi 0.9.8+ page annotations overlay) ---
    const val KEY_READER_STAMPS = "reader_stamps"
    private const val DEFAULT_READER_STAMPS = false

    @Volatile
    private var cachedReaderStamps: Boolean = DEFAULT_READER_STAMPS

    @JvmStatic
    fun getReaderStamps(): Boolean = cachedReaderStamps

    @JvmStatic
    fun putReaderStamps(value: Boolean) {
        Settings.putBoolean(KEY_READER_STAMPS, value)
        cachedReaderStamps = value
    }

    // --- Show Clock (hot-path, cached) ---
    const val KEY_SHOW_CLOCK = "gallery_show_clock"
    private const val DEFAULT_SHOW_CLOCK = true

    @Volatile
    private var cachedShowClock: Boolean = DEFAULT_SHOW_CLOCK

    @JvmStatic
    fun getShowClock(): Boolean = cachedShowClock

    @JvmStatic
    fun putShowClock(value: Boolean) {
        Settings.putBoolean(KEY_SHOW_CLOCK, value)
        cachedShowClock = value
    }

    // --- Show Progress (hot-path, cached) ---
    const val KEY_SHOW_PROGRESS = "gallery_show_progress"
    private const val DEFAULT_SHOW_PROGRESS = true

    @Volatile
    private var cachedShowProgress: Boolean = DEFAULT_SHOW_PROGRESS

    @JvmStatic
    fun getShowProgress(): Boolean = cachedShowProgress

    @JvmStatic
    fun putShowProgress(value: Boolean) {
        Settings.putBoolean(KEY_SHOW_PROGRESS, value)
        cachedShowProgress = value
    }

    // --- Show Battery (hot-path, cached) ---
    const val KEY_SHOW_BATTERY = "gallery_show_battery"
    private const val DEFAULT_SHOW_BATTERY = true

    @Volatile
    private var cachedShowBattery: Boolean = DEFAULT_SHOW_BATTERY

    @JvmStatic
    fun getShowBattery(): Boolean = cachedShowBattery

    @JvmStatic
    fun putShowBattery(value: Boolean) {
        Settings.putBoolean(KEY_SHOW_BATTERY, value)
        cachedShowBattery = value
    }

    // --- Show Page Interval (hot-path, cached) ---
    const val KEY_SHOW_PAGE_INTERVAL = "gallery_show_page_interval"
    private const val DEFAULT_SHOW_PAGE_INTERVAL = true

    @Volatile
    private var cachedShowPageInterval: Boolean = DEFAULT_SHOW_PAGE_INTERVAL

    @JvmStatic
    fun getShowPageInterval(): Boolean = cachedShowPageInterval

    @JvmStatic
    fun putShowPageInterval(value: Boolean) {
        Settings.putBoolean(KEY_SHOW_PAGE_INTERVAL, value)
        cachedShowPageInterval = value
    }

    // --- Volume Page (not hot-path, checked once at reader init) ---
    const val KEY_VOLUME_PAGE = "volume_page"
    private const val DEFAULT_VOLUME_PAGE = false

    @JvmStatic
    fun getVolumePage(): Boolean = Settings.getBoolean(KEY_VOLUME_PAGE, DEFAULT_VOLUME_PAGE)

    @JvmStatic
    fun putVolumePage(value: Boolean) = Settings.putBoolean(KEY_VOLUME_PAGE, value)

    // --- Reverse Volume Page (not hot-path, checked once at reader init) ---
    const val KEY_REVERSE_VOLUME_PAGE = "reverse_volume_page"
    private const val DEFAULT_REVERSE_VOLUME_PAGE = false

    @JvmStatic
    fun getReverseVolumePage(): Boolean = Settings.getBoolean(KEY_REVERSE_VOLUME_PAGE, DEFAULT_REVERSE_VOLUME_PAGE)

    @JvmStatic
    fun putReverseVolumePage(value: Boolean) = Settings.putBoolean(KEY_REVERSE_VOLUME_PAGE, value)

    // --- Reading Fullscreen (hot-path, cached) ---
    const val KEY_READING_FULLSCREEN = "reading_fullscreen"
    private const val DEFAULT_READING_FULLSCREEN = true

    @Volatile
    private var cachedReadingFullscreen: Boolean = DEFAULT_READING_FULLSCREEN

    @JvmStatic
    fun getReadingFullscreen(): Boolean = cachedReadingFullscreen

    @JvmStatic
    fun putReadingFullscreen(value: Boolean) {
        Settings.putBoolean(KEY_READING_FULLSCREEN, value)
        cachedReadingFullscreen = value
    }

    // --- Custom Screen Lightness (hot-path, cached) ---
    const val KEY_CUSTOM_SCREEN_LIGHTNESS = "custom_screen_lightness"
    private const val DEFAULT_CUSTOM_SCREEN_LIGHTNESS = false

    @Volatile
    private var cachedCustomScreenLightness: Boolean = DEFAULT_CUSTOM_SCREEN_LIGHTNESS

    @JvmStatic
    fun getCustomScreenLightness(): Boolean = cachedCustomScreenLightness

    @JvmStatic
    fun putCustomScreenLightness(value: Boolean) {
        Settings.putBoolean(KEY_CUSTOM_SCREEN_LIGHTNESS, value)
        cachedCustomScreenLightness = value
    }

    // --- Screen Lightness (hot-path, cached) ---
    const val KEY_SCREEN_LIGHTNESS = "screen_lightness"
    private const val DEFAULT_SCREEN_LIGHTNESS = 50

    @Volatile
    private var cachedScreenLightness: Int = DEFAULT_SCREEN_LIGHTNESS

    @JvmStatic
    fun getScreenLightness(): Int = cachedScreenLightness

    @JvmStatic
    fun putScreenLightness(value: Int) {
        Settings.putInt(KEY_SCREEN_LIGHTNESS, value)
        cachedScreenLightness = value
    }

    // --- Read Cache Size (not hot-path, checked once) ---
    const val KEY_PREVIEW_CACHE_SIZE = "preview_cache_size"
    fun previewCacheSize(): Int = Settings.getIntFromStr(KEY_PREVIEW_CACHE_SIZE, 128)

    const val KEY_READ_CACHE_SIZE = "read_cache_size"
    const val DEFAULT_READ_CACHE_SIZE = 160

    @JvmStatic
    fun getReadCacheSize(): Int = Settings.getIntFromStr(KEY_READ_CACHE_SIZE, DEFAULT_READ_CACHE_SIZE)

    // --- Show Read Progress (not hot-path, checked once) ---
    const val KEY_SHOW_READ_PROGRESS = "show_read_progress"
    private const val DEFAULT_SHOW_READ_PROGRESS = true

    @JvmStatic
    fun getShowReadProgress(): Boolean = Settings.getBoolean(KEY_SHOW_READ_PROGRESS, DEFAULT_SHOW_READ_PROGRESS)

    @JvmStatic
    fun setShowReadProgress(value: Boolean) = Settings.putBoolean(KEY_SHOW_READ_PROGRESS, value)

    // --- Listener for SP changes to keep volatile cache in sync ---

    private val preferenceChangeListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            when (key) {
                KEY_READING_DIRECTION -> cachedReadingDirection = GalleryView.sanitizeLayoutMode(
                    Settings.getIntFromStr(KEY_READING_DIRECTION, DEFAULT_READING_DIRECTION)
                )
                KEY_PAGE_SCALING -> cachedPageScaling = GalleryView.sanitizeScaleMode(
                    Settings.getIntFromStr(KEY_PAGE_SCALING, DEFAULT_PAGE_SCALING)
                )
                KEY_START_POSITION -> cachedStartPosition = GalleryView.sanitizeStartPosition(
                    Settings.getIntFromStr(KEY_START_POSITION, DEFAULT_START_POSITION)
                )
                KEY_SPREAD_READING -> cachedSpreadReading = readSpreadReading()
                KEY_SPLIT_WIDE_PAGES -> cachedSplitWidePages =
                    Settings.getBoolean(KEY_SPLIT_WIDE_PAGES, DEFAULT_SPLIT_WIDE_PAGES)
                KEY_STRAIGHTEN_SIDEWAYS -> cachedStraightenSideways =
                    Settings.getBoolean(KEY_STRAIGHTEN_SIDEWAYS, DEFAULT_STRAIGHTEN_SIDEWAYS)
                KEY_KEEP_SCREEN_ON -> cachedKeepScreenOn =
                    Settings.getBoolean(KEY_KEEP_SCREEN_ON, DEFAULT_KEEP_SCREEN_ON)
                KEY_READER_CONTINUATION -> cachedReaderContinuation =
                    Settings.getBoolean(KEY_READER_CONTINUATION, DEFAULT_READER_CONTINUATION)
                KEY_READER_CONTINUATION_SWIPE -> cachedReaderContinuationSwipe =
                    Settings.getBoolean(KEY_READER_CONTINUATION_SWIPE, DEFAULT_READER_CONTINUATION_SWIPE)
                KEY_READER_STAMPS -> cachedReaderStamps =
                    Settings.getBoolean(KEY_READER_STAMPS, DEFAULT_READER_STAMPS)
                KEY_SHOW_CLOCK -> cachedShowClock =
                    Settings.getBoolean(KEY_SHOW_CLOCK, DEFAULT_SHOW_CLOCK)
                KEY_SHOW_PROGRESS -> cachedShowProgress =
                    Settings.getBoolean(KEY_SHOW_PROGRESS, DEFAULT_SHOW_PROGRESS)
                KEY_SHOW_BATTERY -> cachedShowBattery =
                    Settings.getBoolean(KEY_SHOW_BATTERY, DEFAULT_SHOW_BATTERY)
                KEY_SHOW_PAGE_INTERVAL -> cachedShowPageInterval =
                    Settings.getBoolean(KEY_SHOW_PAGE_INTERVAL, DEFAULT_SHOW_PAGE_INTERVAL)
                KEY_READING_FULLSCREEN -> cachedReadingFullscreen =
                    Settings.getBoolean(KEY_READING_FULLSCREEN, DEFAULT_READING_FULLSCREEN)
                KEY_CUSTOM_SCREEN_LIGHTNESS -> cachedCustomScreenLightness =
                    Settings.getBoolean(KEY_CUSTOM_SCREEN_LIGHTNESS, DEFAULT_CUSTOM_SCREEN_LIGHTNESS)
                KEY_SCREEN_LIGHTNESS -> cachedScreenLightness =
                    Settings.getInt(KEY_SCREEN_LIGHTNESS, DEFAULT_SCREEN_LIGHTNESS)
            }
        }

    /**
     * Initialize cached volatile fields from SharedPreferences and register
     * a change listener to keep them in sync. Must be called after
     * [Settings.initialize] has set up the SharedPreferences instance.
     */
    @JvmStatic
    fun initialize() {
        val prefs = Settings.getPreferences()

        // Populate volatile caches from current SP values
        cachedReadingDirection = GalleryView.sanitizeLayoutMode(
            Settings.getIntFromStr(KEY_READING_DIRECTION, DEFAULT_READING_DIRECTION)
        )
        cachedPageScaling = GalleryView.sanitizeScaleMode(
            Settings.getIntFromStr(KEY_PAGE_SCALING, DEFAULT_PAGE_SCALING)
        )
        cachedStartPosition = GalleryView.sanitizeStartPosition(
            Settings.getIntFromStr(KEY_START_POSITION, DEFAULT_START_POSITION)
        )
        cachedKeepScreenOn = Settings.getBoolean(KEY_KEEP_SCREEN_ON, DEFAULT_KEEP_SCREEN_ON)
        cachedSplitWidePages = Settings.getBoolean(KEY_SPLIT_WIDE_PAGES, DEFAULT_SPLIT_WIDE_PAGES)
        cachedStraightenSideways = Settings.getBoolean(KEY_STRAIGHTEN_SIDEWAYS, DEFAULT_STRAIGHTEN_SIDEWAYS)
        cachedSpreadReading = readSpreadReading()
        cachedReaderContinuation = Settings.getBoolean(
            KEY_READER_CONTINUATION, DEFAULT_READER_CONTINUATION
        )
        cachedReaderContinuationSwipe = Settings.getBoolean(
            KEY_READER_CONTINUATION_SWIPE, DEFAULT_READER_CONTINUATION_SWIPE
        )
        cachedReaderStamps = Settings.getBoolean(
            KEY_READER_STAMPS, DEFAULT_READER_STAMPS
        )
        cachedShowClock = Settings.getBoolean(KEY_SHOW_CLOCK, DEFAULT_SHOW_CLOCK)
        cachedShowProgress = Settings.getBoolean(KEY_SHOW_PROGRESS, DEFAULT_SHOW_PROGRESS)
        cachedShowBattery = Settings.getBoolean(KEY_SHOW_BATTERY, DEFAULT_SHOW_BATTERY)
        cachedShowPageInterval = Settings.getBoolean(KEY_SHOW_PAGE_INTERVAL, DEFAULT_SHOW_PAGE_INTERVAL)
        cachedReadingFullscreen = Settings.getBoolean(KEY_READING_FULLSCREEN, DEFAULT_READING_FULLSCREEN)
        cachedCustomScreenLightness = Settings.getBoolean(
            KEY_CUSTOM_SCREEN_LIGHTNESS, DEFAULT_CUSTOM_SCREEN_LIGHTNESS
        )
        cachedScreenLightness = Settings.getInt(KEY_SCREEN_LIGHTNESS, DEFAULT_SCREEN_LIGHTNESS)

        // Register listener (strong reference held by this object, never GC'd)
        prefs.registerOnSharedPreferenceChangeListener(preferenceChangeListener)

        // Reader page decodes are sampled by the effective scale mode (owner
        // decision 2026-10-06); read live, so a settings change reaches the
        // next decode.
        Image.pageFitSource = ::getPageFit
        // Wide pages read as halves are sampled for the half-page fit (FW-1).
        Image.splitWideSource = ::isSplitWideEffective
    }

    /** How the reader shows a page at 1x zoom: reading direction + scale mode. */
    @JvmStatic
    fun getPageFit(): PageFit = PageFit.of(cachedReadingDirection, cachedPageScaling)
}
