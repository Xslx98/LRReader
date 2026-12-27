package com.lanraragi.framework.lib.image

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ImageDecoder
import android.graphics.ImageDecoder.ALLOCATOR_DEFAULT
import android.graphics.ImageDecoder.ALLOCATOR_SOFTWARE
import android.graphics.ImageDecoder.DecodeException
import android.graphics.ImageDecoder.ImageInfo
import android.graphics.ImageDecoder.Source
import android.graphics.PixelFormat
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.util.Log
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.toDrawable
import com.lanraragi.framework.util.TraceSections
import com.lanraragi.framework.util.traceSection
import java.io.FileInputStream
import java.nio.channels.FileChannel
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min


// The reader's sampling inputs (fit, split, sideways) are read once per decode
// and kept on the image, so a stale decode can be told apart.
class Image @Suppress("LongParameterList") private constructor(
    source: FileInputStream?,
    drawable: Drawable? = null,
    val hardware: Boolean = false,
    targetWidth: Int = 0,
    targetHeight: Int = 0,
    /** Extra sampling factor; 2 on the retry after an OutOfMemoryError (audit C11). */
    sampleMultiplier: Int = 1,
    /**
     * The reader fit this page was sampled for, read once per reader [decode]
     * call; null for every other image (thumbnails, drawables), which no
     * scale-mode change makes stale. GalleryProvider refuses a page whose fit
     * is no longer the reader's.
     */
    val readerFit: PageFit? = null,
    /**
     * Whether this reader page was sampled for split wide pages
     * ([splitWideSource], read once per [decode] like [readerFit]). Only
     * meaningful when [readerFit] is set; GalleryProvider refuses a page
     * sampled under the other value.
     */
    val readerSplitWide: Boolean = false,
    /**
     * Asked once per decode with the page's source size: true when the reader
     * shows this page turned sideways and split ([readerRotated]). Only asked
     * for a reader page ([readerFit] set) sampled for split wide pages
     * ([readerSplitWide]) whose size, turned, is wide enough to split.
     */
    sideways: (Int, Int) -> Boolean = NEVER_SIDEWAYS,
    val release: () -> Unit? = {},
) {
    private val mDrawableRef = AtomicReference<Drawable?>(null)
    private var mBitmap: Bitmap? = null
    private var mStickerBitmap: Bitmap? = null  // Cached bitmap for non-BitmapDrawable texImage
    private var mUploadCopy: Bitmap? = null  // ARGB_8888 copy of an F16/1010102/565 page (audit C14)
    private var mReferences = 0

    // Animated pages (audit 2026-10-04 C13): one software render per frame, not
    // one per uploaded tile, at the drawable's own frame interval.
    private val mFrameDirty = java.util.concurrent.atomic.AtomicBoolean(true)
    private var mCanvas: Canvas? = null

    @Volatile
    private var mNextFrameDelayMs: Long = DEFAULT_FRAME_DELAY_MS

    val animated: Boolean
    val width: Int
    val height: Int

    /**
     * The page's size in its file, before sampling (the decoder's header, or
     * the bitmap's own size for an image built from a drawable). The
     * reader matches pages by it; [width] / [height] are what was decoded.
     */
    val sourceWidth: Int
    val sourceHeight: Int

    /**
     * Whether [sourceWidth] / [sourceHeight] came from the decoder's header,
     * the size the sideways predicate is asked with; otherwise it was never
     * asked, and the provider takes the page as it is.
     */
    internal val sourceFromHeader: Boolean

    /**
     * Whether this reader page was sampled to be shown turned sideways and
     * split ([sideways] said so at its header): each half of the turned page
     * then keeps its own 1x fit ([readerSampleSize]).
     */
    val readerRotated: Boolean

    /**
     * Native bytes this page keeps resident, for the reader cache budget (audit
     * PERF-07): the decoded bitmap plus the ARGB_8888 upload copy [texImage]
     * makes for other configs (an RGBA_F16 page holds 8 + 4 bytes per pixel).
     * Fixed at decode, so the LRU sees the same size on put and on remove.
     */
    val byteCount: Int

    init {
        // Decodes without a target outside the reader keep the screen rule.
        val pageFit = readerFit ?: PageFit.ORIGIN
        var headerWidth = 0
        var headerHeight = 0
        var rotated = false
        source?.let {
            val fileSize = source.channel.size()
            // Sampling depends on the pixel size and the target only (audit
            // 2026-10-06c PERF-01): the old EhViewer floor of fileSize / 10 MiB + 1
            // halved large lossless pages that already fit the screen.
            val src = ImageDecoder.createSource(
                source.channel.map(
                    FileChannel.MapMode.READ_ONLY, 0,
                    fileSize
                )
            )
            try {
                mDrawableRef.set(
                    ImageDecoder.decodeDrawable(src) { decoder: ImageDecoder, info: ImageInfo, _: Source ->
                        decoder.allocator =
                            if (hardware) ALLOCATOR_DEFAULT else ALLOCATOR_SOFTWARE
                        // Sadly we must use software memory since we need copy it to tile buffer, fuck glgallery
                        // Idk it will cause how much performance regression
                        // Thumbnail loads pass an explicit target; the reader
                        // passes none and samples by its scale mode.
                        headerWidth = info.size.width
                        headerHeight = info.size.height
                        rotated = turnsForReader(readerFit, readerSplitWide, headerWidth, headerHeight, sideways)
                        val sampleSize = computeDecodeSampleSize(
                            headerWidth, headerHeight,
                            targetWidth, targetHeight, sampleMultiplier, pageFit, readerSplitWide, rotated
                        )
                        if (Log.isLoggable(TAG, Log.DEBUG)) {
                            Log.d(
                                TAG,
                                "decode ${info.size.width}x${info.size.height}" +
                                    " sample=$sampleSize" +
                                    " target=${targetWidth}x$targetHeight fit=$pageFit split=$readerSplitWide" +
                                    " rotated=$rotated"
                            )
                        }
                        decoder.setTargetSampleSize(sampleSize)
                        // Don't
                    }
                )
            } catch (e: DecodeException) {
                // ImageDecoder 失败时回退到 BitmapFactory
                try {
                    // 重置流位置以便重新读取
                    source.channel.position(0)
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeStream(source, null, bounds)
                    source.channel.position(0)
                    headerWidth = bounds.outWidth
                    headerHeight = bounds.outHeight
                    rotated = turnsForReader(readerFit, readerSplitWide, headerWidth, headerHeight, sideways)
                    val bitmap = decodeSampledBitmap(
                        source, headerWidth, headerHeight,
                        targetWidth, targetHeight, sampleMultiplier, pageFit, readerSplitWide, rotated
                    )
                    mDrawableRef.set(bitmap?.toDrawable(Resources.getSystem()))
                } catch (fallbackException: Exception) {
                    ImageTelemetry.recordException(fallbackException)
                    throw Exception("Android 9 解码失败", e)
                }
            }
            // Should we lazy decode it?
        }
        if (mDrawableRef.get() == null) {
            mDrawableRef.set(
                checkNotNull(drawable) { "Image decode failed and no fallback drawable" }
            )
        }

        if (readerFit != null && !hardware) convertForUpload()

        // Compute immutable properties from the guaranteed non-null drawable
        val initDrawable = checkNotNull(mDrawableRef.get()) {
            "Image has no drawable after initialization"
        }
        animated = initDrawable is AnimatedImageDrawable
        width = (initDrawable as? BitmapDrawable)?.bitmap?.width
            ?: initDrawable.intrinsicWidth
        height = (initDrawable as? BitmapDrawable)?.bitmap?.height
            ?: initDrawable.intrinsicHeight
        if (headerWidth > 0 && headerHeight > 0) {
            // The size the sideways predicate was asked with: the provider's
            // staleness check must see the same one, or a page could be
            // refused forever. ImageDecoder's header size already follows the
            // EXIF orientation it applies; BitmapFactory applies none.
            sourceWidth = headerWidth
            sourceHeight = headerHeight
            sourceFromHeader = true
        } else {
            sourceWidth = width
            sourceHeight = height
            sourceFromHeader = false
        }
        readerRotated = rotated
        val bitmap = (initDrawable as? BitmapDrawable)?.bitmap
        byteCount = if (bitmap == null) {
            width * height * ARGB_8888_BYTES
        } else {
            residentBytes(width, height, bitmap.allocationByteCount, bitmap.config)
        }
        if (animated) initDrawable.callback = FrameClock()
    }

    /**
     * A reader page goes to the GL tile upload, which reads ARGB_8888 only. A
     * 16-bit PNG or 10-bit AVIF/HEIF page decodes to another config; convert it
     * here, on the decoder thread, instead of at the first tile upload on the
     * GL render thread (a frame spike per page), and drop the source so the
     * page holds 4 bytes per pixel, not 8 + 4 (Neon audit 2026-12-10 P10).
     * An OutOfMemoryError frees the source and propagates, so the decode is
     * retried at half size like any other OOM ([decodeWithOomRetry]); a copy
     * that fails otherwise leaves the source for [texImage] to copy.
     */
    private fun convertForUpload() {
        val source = (mDrawableRef.get() as? BitmapDrawable)?.bitmap ?: return
        if (!needsArgb8888Copy(source.config) || source.config == Bitmap.Config.HARDWARE) return
        val copy = try {
            source.copy(Bitmap.Config.ARGB_8888, false)
        } catch (e: OutOfMemoryError) {
            source.recycle()
            throw e
        } ?: return
        mDrawableRef.set(copy.toDrawable(Resources.getSystem()))
        source.recycle()
    }

    val isRecycled: Boolean
        get() = mDrawableRef.get() == null

    @Synchronized
    fun recycle() {
        val drawable = mDrawableRef.getAndSet(null) ?: return
        (drawable as? AnimatedImageDrawable)?.stop()
        if (drawable is BitmapDrawable) {
            drawable.bitmap?.recycle()
        }
        drawable.callback = null
        mBitmap?.recycle()
        mBitmap = null
        mStickerBitmap?.recycle()
        mStickerBitmap = null
        mCanvas = null
        mUploadCopy?.recycle()
        mUploadCopy = null
        release()
    }

    private fun prepareBitmap() {
        if (mBitmap != null) return
        try {
            mBitmap = createBitmap(width, height)
        } catch (e: OutOfMemoryError) {
            mBitmap = null
            Log.e(TAG, "OOM creating bitmap ${width}x${height}")
        }
    }

    private fun updateBitmap() {
        prepareBitmap()
        val bitmap = mBitmap ?: return
        val drawable = mDrawableRef.get() ?: return
        if (!mFrameDirty.getAndSet(false)) return
        val canvas = mCanvas ?: Canvas(bitmap).also { mCanvas = it }
        bitmap.eraseColor(android.graphics.Color.TRANSPARENT)
        drawable.draw(canvas)
    }

    /** The animation loop moved to the next frame; the next tile upload re-renders it. */
    fun advanceFrame() {
        mFrameDirty.set(true)
    }

    /**
     * On a software canvas AnimatedImageDrawable schedules its own next frame via
     * scheduleSelf; capturing that time gives the real frame interval (it was a
     * hard-coded 10 ms, redrawing ~100 times a second).
     */
    private inner class FrameClock : Drawable.Callback {
        override fun invalidateDrawable(who: Drawable) = Unit

        override fun scheduleDrawable(who: Drawable, what: Runnable, `when`: Long) {
            mNextFrameDelayMs = `when` - android.os.SystemClock.uptimeMillis()
        }

        override fun unscheduleDrawable(who: Drawable, what: Runnable) = Unit
    }

    @Synchronized
    fun obtain(): Boolean {
        return if (isRecycled) {
            false
        } else {
            ++mReferences
            true
        }
    }

    @Synchronized
    fun release() {
        --mReferences
        if (mReferences <= 0 && !isRecycled) {
            recycle()
        }
    }

    @Synchronized
    fun getDrawable(): Drawable {
        check(obtain()) { "Recycled!" }
        return checkNotNull(mDrawableRef.get()) {
            "Drawable became null after obtain succeeded"
        }
    }

    @Synchronized
    fun texImage(init: Boolean, offsetX: Int, offsetY: Int, width: Int, height: Int) {
        check(!hardware) { "Hardware buffer cannot be used in glgallery" }
        try {
            val drawable = mDrawableRef.get() ?: return  // Recycled — bail out
            val bitmap: Bitmap = if (animated) {
                updateBitmap()
                mBitmap ?: return
            } else {
                if (drawable is BitmapDrawable) {
                    val bmp = drawable.bitmap
                    if (bmp == null || bmp.isRecycled) return  // Bitmap already recycled
                    if (needsArgb8888Copy(bmp.config)) {
                        // The native upload copies 4 bytes per pixel. Reader pages
                        // are converted at decode ([convertForUpload]); this covers
                        // other images and a conversion whose copy failed.
                        mUploadCopy?.takeIf { !it.isRecycled }
                            ?: bmp.copy(Bitmap.Config.ARGB_8888, false).also { mUploadCopy = it }
                            ?: return
                    } else {
                        bmp
                    }
                } else {
                    // Cache the sticker bitmap to avoid re-creating per tile
                    var cached = mStickerBitmap
                    if (cached == null || cached.isRecycled) {
                        cached = createBitmap(
                            drawable.intrinsicWidth,
                            drawable.intrinsicHeight
                        )
                        mStickerBitmap = cached
                    }
                    val canvas = Canvas(cached)
                    drawable.setBounds(0, 0, cached.width, cached.height)
                    drawable.draw(canvas)
                    cached
                }
            }
            nativeTexImage(
                bitmap,
                init,
                offsetX,
                offsetY,
                width,
                height
            )
        } catch (e: Exception) {
            // Catch all exceptions (ClassCastException, NPE from race, etc.)
            ImageTelemetry.recordException(e)
            return
        } catch (e: OutOfMemoryError) {
            // An Error, which the catch above does not see: the sticker bitmap
            // allocation would kill the GL thread (audit STAB-07). Skip the
            // tile like prepareBitmap does.
            Log.e(TAG, "OOM preparing a texture upload", e)
        }
    }

    fun start() {
        (mDrawableRef.get() as? AnimatedImageDrawable)?.start()
    }

    val delay: Int
        get() = if (animated) frameDelay(mNextFrameDelayMs) else 0

    @get:SuppressWarnings("deprecation")
    val isOpaque: Boolean
        get() {
            return mDrawableRef.get()?.opacity == PixelFormat.OPAQUE
        }

    companion object {
        private const val TAG = "Image"
        internal const val OOM_RETRY_MULTIPLIER = 2

        /** Bitmaps the native tile upload cannot read directly (it requires RGBA_8888). */
        internal fun needsArgb8888Copy(config: Bitmap.Config?): Boolean = config != Bitmap.Config.ARGB_8888

        private const val ARGB_8888_BYTES = 4

        /** See [isTallStrip]. */
        private const val TALL_STRIP_ASPECT_FACTOR = 2L

        /** See [byteCount]: [sourceBytes] plus a 4-byte-per-pixel upload copy when one is needed. */
        internal fun residentBytes(width: Int, height: Int, sourceBytes: Int, config: Bitmap.Config?): Int {
            val uploadCopy = width * height * ARGB_8888_BYTES
            return if (needsArgb8888Copy(config)) sourceBytes + uploadCopy else sourceBytes
        }

        internal const val DEFAULT_FRAME_DELAY_MS = 100L
        internal const val MIN_FRAME_DELAY_MS = 16L
        internal const val MAX_FRAME_DELAY_MS = 1000L

        /** Next-frame wait for an animated page: the drawable's interval, at most 60 fps. */
        internal fun frameDelay(scheduledMs: Long): Int =
            scheduledMs.coerceIn(MIN_FRAME_DELAY_MS, MAX_FRAME_DELAY_MS).toInt()
        var screenWidth: Int = 0
        var screenHeight: Int = 0

        init {
            // Self-load: nativeTexImage is an external fun and
            // JNI binds lazily on first call — without this, the GL reader
            // crashes with UnsatisfiedLinkError on the GLThread (caught by AVD
            // smoke after the eager Native.initialize() loader was removed).
            try {
                System.loadLibrary("lrreader")
            } catch (e: UnsatisfiedLinkError) {
                // JVM unit tests have no native libs; on device a real load
                // failure resurfaces at the first nativeTexImage call.
                Log.w(TAG, "liblrreader load failed")
            }
        }

        /**
         * Screen size for reader sampling. Called synchronously at boot and again on
         * every configuration change (audit 2026-10-04 C11: it used to run async, so
         * early decodes saw 0x0 and decoded at full size, and it never followed
         * rotation or fold/unfold). Reads the display, not the application
         * resources, whose configuration is frozen at process start.
         */
        @JvmStatic
        fun initialize(context: android.content.Context) {
            val metrics = android.util.DisplayMetrics()
            val display = context.getSystemService(android.hardware.display.DisplayManager::class.java)
                ?.getDisplay(android.view.Display.DEFAULT_DISPLAY)
            if (display != null) {
                @Suppress("DEPRECATION")
                display.getRealMetrics(metrics)
            } else {
                metrics.setTo(context.resources.displayMetrics)
            }
            screenWidth = metrics.widthPixels
            screenHeight = metrics.heightPixels
        }

        /**
         * Largest integer sample size that keeps both decoded dimensions at or
         * above the target (quality floor). Non-positive targets disable
         * sampling. Pure math — unit tested on the JVM.
         */
        @JvmStatic
        fun computeSampleSize(
            srcWidth: Int,
            srcHeight: Int,
            targetWidth: Int,
            targetHeight: Int,
        ): Int {
            if (targetWidth <= 0 || targetHeight <= 0) return 1
            return min(srcWidth / targetWidth, srcHeight / targetHeight)
                .coerceAtLeast(1)
        }

        /**
         * Effective reader fit for decodes without a target. ReadingSettings
         * installs a source that follows the reading direction and scale mode;
         * until then (and in JVM tests) pages are sampled for FIT, the default.
         */
        @Volatile
        @JvmStatic
        var pageFitSource: () -> PageFit = { PageFit.FIT }

        /**
         * Whether the reader splits wide pages into two screens (portrait,
         * pager modes): such a page is then sampled so each half keeps its own
         * 1x fit ([readerSampleSize]). ReadingSettings installs the source;
         * until then (and in JVM tests) nothing is split.
         */
        @Volatile
        @JvmStatic
        var splitWideSource: () -> Boolean = { false }

        /**
         * Width / height above which a page counts as a two-page spread that
         * the reader splits into halves. Real two-page scans are 1.21-1.50;
         * 1.0-1.15 is near-square single art, which stays whole (owner
         * decision 2026-12-11, D2). Two-page pairing keeps its own 1.0.
         */
        const val SPLIT_WIDE_ASPECT = 1.15f

        /**
         * Whether a reader page of source size [width] x [height] is sampled
         * turned ([readerRotated]): only when split is on, the size is known,
         * the turned page is wide enough to split, and [sideways] agrees.
         */
        private fun turnsForReader(
            fit: PageFit?,
            splitWide: Boolean,
            width: Int,
            height: Int,
            sideways: (Int, Int) -> Boolean,
        ): Boolean = fit != null && splitWide && width > 0 && height > 0 &&
            isSplitWide(height, width) && sideways(width, height)

        /** No page is shown sideways: the [decode] default. */
        @JvmField
        val NEVER_SIDEWAYS: (Int, Int) -> Boolean = { _, _ -> false }

        /**
         * Reader page sample by scale mode (owner decision 2026-10-06, audits
         * R1 / PERF-02): the decoded page is never smaller than what [fit]
         * shows at 1x zoom, in EITHER orientation of the screen, so a rotation
         * handled in place (decoded pages are kept) never shows a page below
         * its 1x size.
         * - FIT: the page fits inside the screen -> the larger ratio; the
         *   smaller of the portrait and landscape samples. A tall strip
         *   ([isTallStrip]) is sampled as in FIT_WIDTH instead: at 1x it is a
         *   sliver the reader always zooms to the screen width, and the
         *   height-bound sample left a 900x9456 strip 300 px wide, blurry at
         *   that zoom (owner decision 2026-12-02).
         * - FIT_WIDTH (pager fit width, every top-to-bottom page): the width
         *   ratio against the longer screen side. Tall strips keep full width
         *   whatever their height (the earlier "strips stay sharp" ruling);
         *   wide pages are bounded.
         * - FIT_HEIGHT: the height ratio against the longer screen side.
         * - ORIGIN (origin / fixed scale): the page is drawn 1:1 from the
         *   decoded bitmap, so the old rule stays: both decoded sides at or
         *   above the current screen ([computeSampleSize]).
         * Pinch zoom above 1x magnifies the decoded bitmap; nothing re-decodes.
         * With [splitWide] a page wider than [SPLIT_WIDE_ASPECT] is shown as two
         * halves in portrait, so the sample is also kept at or below each half's
         * own 1x portrait fit ([halfSampleSize]): the whole-page rules above let
         * a 4199x3000 scan's half reach only 1049 px on a 1080 px screen
         * (FW-1, owner decision 2026-12-11, D3).
         * With [rotated] (and [splitWide]) the page is a two-page spread stored
         * sideways, shown turned a quarter and split: the turned page
         * ([srcHeight] x [srcWidth]) keeps its whole and half 1x fits the same
         * way, and the whole-page sample of the page as stored still holds for
         * where it is shown unturned (landscape), so the smallest wins
         * (plan-straighten-sideways-spreads-2026-12 §6).
         * A non-positive screen size disables sampling.
         */
        @JvmStatic
        internal fun readerSampleSize(
            srcWidth: Int,
            srcHeight: Int,
            screenW: Int,
            screenH: Int,
            fit: PageFit,
            splitWide: Boolean = false,
            rotated: Boolean = false,
        ): Int {
            if (screenW <= 0 || screenH <= 0) return 1
            val whole = wholeSampleSize(srcWidth, srcHeight, screenW, screenH, fit)
            if (!splitWide) return whole
            if (rotated && isSplitWide(srcHeight, srcWidth)) {
                // The turned page by every rule (whole and halves), and the
                // page as stored for where it shows unturned.
                val turned = min(
                    wholeSampleSize(srcHeight, srcWidth, screenW, screenH, fit),
                    halfSampleSize(srcHeight, srcWidth, screenW, screenH, fit)
                )
                return min(whole, turned)
            }
            if (!isSplitWide(srcWidth, srcHeight)) return whole
            return min(whole, halfSampleSize(srcWidth, srcHeight, screenW, screenH, fit))
        }

        /** Whether a page of this size is split into halves when splitting is on. */
        @JvmStatic
        fun isSplitWide(width: Int, height: Int): Boolean =
            width > 0 && height > 0 && width > height * SPLIT_WIDE_ASPECT

        /**
         * The sample at which one half ([srcWidth] / 2 wide) still fills its
         * portrait fit at 1x. FIT_HEIGHT and ORIGIN already keep the height
         * or every pixel, so their whole-page sample stands.
         */
        private fun halfSampleSize(srcWidth: Int, srcHeight: Int, screenW: Int, screenH: Int, fit: PageFit): Int {
            val shortSide = min(screenW, screenH)
            val longSide = max(screenW, screenH)
            val halfWidth = srcWidth / 2
            val sample = when (fit) {
                PageFit.FIT -> max(halfWidth / shortSide, srcHeight / longSide)
                PageFit.FIT_WIDTH -> halfWidth / shortSide
                PageFit.FIT_HEIGHT, PageFit.ORIGIN -> Int.MAX_VALUE
            }
            return sample.coerceAtLeast(1)
        }

        private fun wholeSampleSize(srcWidth: Int, srcHeight: Int, screenW: Int, screenH: Int, fit: PageFit): Int {
            val longSide = max(screenW, screenH)
            val widthSample = srcWidth / longSide
            val sample = when (fit) {
                PageFit.FIT -> if (isTallStrip(srcWidth, srcHeight, screenW, screenH)) {
                    widthSample
                } else {
                    min(
                        max(srcWidth / screenW, srcHeight / screenH),
                        max(srcWidth / screenH, srcHeight / screenW)
                    )
                }
                PageFit.FIT_WIDTH -> widthSample
                PageFit.FIT_HEIGHT -> srcHeight / longSide
                PageFit.ORIGIN -> computeSampleSize(srcWidth, srcHeight, screenW, screenH)
            }
            return sample.coerceAtLeast(1)
        }

        /**
         * A page at least [TALL_STRIP_ASPECT_FACTOR] times the screen's own
         * aspect ratio (height / width, portrait): in FIT it shows narrower
         * than half the screen width even in portrait. Independent of the
         * current orientation, like every [readerSampleSize] rule.
         */
        private fun isTallStrip(srcWidth: Int, srcHeight: Int, screenW: Int, screenH: Int): Boolean {
            if (srcWidth <= 0 || screenW <= 0 || screenH <= 0) return false
            val longSide = max(screenW, screenH).toLong()
            val shortSide = min(screenW, screenH).toLong()
            return srcHeight.toLong() * shortSide >= TALL_STRIP_ASPECT_FACTOR * longSide * srcWidth
        }

        /**
         * Sample size for one decode: the thumbnail-target sample, or for the
         * reader (no target) [readerSampleSize] for [fit], times
         * [sampleMultiplier] (2 on the OOM retry). Deliberately ignores the file
         * size (audit 2026-10-06c PERF-01); there is no pixel cap, the fit plus
         * the OOM retry bound memory.
         */
        @JvmStatic
        @Suppress("LongParameterList")
        internal fun computeDecodeSampleSize(
            srcWidth: Int,
            srcHeight: Int,
            targetWidth: Int,
            targetHeight: Int,
            sampleMultiplier: Int,
            fit: PageFit = pageFitSource(),
            splitWide: Boolean = false,
            rotated: Boolean = false,
        ): Int {
            val sample = if (targetWidth > 0 && targetHeight > 0) {
                computeSampleSize(srcWidth, srcHeight, targetWidth, targetHeight)
            } else {
                readerSampleSize(srcWidth, srcHeight, screenWidth, screenHeight, fit, splitWide, rotated)
            }
            return sample * sampleMultiplier.coerceAtLeast(1)
        }

        /**
         * BitmapFactory decode (ImageDecoder fallback) of a [srcWidth] x
         * [srcHeight] page (its bounds, read by the caller) with the same
         * sampling as the main path ([computeDecodeSampleSize]).
         */
        @Suppress("LongParameterList")
        private fun decodeSampledBitmap(
            source: FileInputStream,
            srcWidth: Int,
            srcHeight: Int,
            targetWidth: Int,
            targetHeight: Int,
            sampleMultiplier: Int,
            pageFit: PageFit,
            splitWide: Boolean,
            rotated: Boolean,
        ): Bitmap? {
            val option = BitmapFactory.Options().apply {
                inSampleSize = computeDecodeSampleSize(
                    srcWidth, srcHeight,
                    targetWidth, targetHeight, sampleMultiplier, pageFit, splitWide, rotated
                )
            }
            return BitmapFactory.decodeStream(source, null, option)
        }

        /**
         * Reader page decode: sampled by the reader's scale mode
         * ([pageFitSource]); [sideways] says, from the page's source size,
         * whether it is shown turned and split ([readerRotated]).
         */
        @JvmStatic
        fun decode(
            stream: FileInputStream,
            hardware: Boolean = true,
            sideways: (Int, Int) -> Boolean = NEVER_SIDEWAYS,
        ): Image? = decode(stream, hardware, null, sideways)

        fun decode(
            stream: FileInputStream,
            hardware: Boolean,
            sampling: ReaderSampling?,
            sideways: (Int, Int) -> Boolean = NEVER_SIDEWAYS,
        ): Image? {
            val fit = sampling?.fit ?: pageFitSource()
            val split = sampling?.splitWide ?: splitWideSource()
            return traceSection(TraceSections.READER_DECODE) {
                retryOnOutOfMemory(rewind = { stream.channel.position(0) }) { multiplier ->
                    Image(
                        stream, hardware = hardware, sampleMultiplier = multiplier,
                        readerFit = fit, readerSplitWide = split, sideways = sideways,
                    )
                }
            }
        }

        /**
         * Decode with a target-size hint: the result is sampled so both
         * dimensions stay >= the target. Used by thumbnail loads (Conaco);
         * the reader path uses the no-hint overload above.
         */
        @JvmStatic
        fun decode(
            stream: FileInputStream,
            hardware: Boolean,
            targetWidth: Int,
            targetHeight: Int,
        ): Image? {
            return retryOnOutOfMemory(rewind = { stream.channel.position(0) }) { multiplier ->
                Image(
                    stream,
                    hardware = hardware,
                    targetWidth = targetWidth,
                    targetHeight = targetHeight,
                    sampleMultiplier = multiplier,
                    // No readerFit: target-size loads keep the old
                    // screen rule (both sides >= the target), not a scale mode.
                )
            }
        }

        /**
         * Runs [attempt] at sample multiplier 1; on OutOfMemoryError rewinds and
         * retries once at [OOM_RETRY_MULTIPLIER] (audit 2026-10-04 C11: no general
         * pixel cap; since 2026-10-06 the scale-mode sample of [readerSampleSize]
         * bounds pages that are large in one dimension). A second OOM or any exception yields null, which
         * callers already show as "decode failed" instead of a spinner forever.
         * [decodeResult] keeps the reason instead.
         */
        internal fun <T> retryOnOutOfMemory(rewind: () -> Unit, attempt: (Int) -> T): T? =
            (decodeWithOomRetry(rewind, attempt) as? DecodeResult.Ok)?.value

        /**
         * Reader-page decode like [decode] that reports WHY it failed
         * ([DecodeResult.OutOfMemory] vs [DecodeResult.Failed]) so a valid page
         * the device cannot show is not mistaken for a damaged file (audit
         * 2026-10-06d PERF-01).
         */
        fun decodeResult(
            stream: FileInputStream,
            hardware: Boolean = true,
            sideways: (Int, Int) -> Boolean = NEVER_SIDEWAYS,
        ): DecodeResult<Image> = decodeResult(stream, hardware, null, sideways)

        fun decodeResult(
            stream: FileInputStream,
            hardware: Boolean,
            sampling: ReaderSampling?,
            sideways: (Int, Int) -> Boolean = NEVER_SIDEWAYS,
        ): DecodeResult<Image> {
            // Sampled by the reader's scale mode, read once, like [decode].
            val fit = sampling?.fit ?: pageFitSource()
            val split = sampling?.splitWide ?: splitWideSource()
            return traceSection(TraceSections.READER_DECODE) {
                decodeWithOomRetry(rewind = { stream.channel.position(0) }) { multiplier ->
                    Image(
                        stream, hardware = hardware, sampleMultiplier = multiplier,
                        readerFit = fit, readerSplitWide = split, sideways = sideways,
                    )
                }
            }
        }

        @JvmStatic
        fun decode(drawable: Drawable?, hardware: Boolean = true): Image? {
            try {
                return Image(null, drawable, hardware = hardware)
            } catch (e: Exception) {
                e.printStackTrace()
                ImageTelemetry.recordException(e)
                return null
            }
        }

//        @JvmStatic
//        fun decode(buffer: ByteBuffer, hardware: Boolean = true, release: () -> Unit? = {}): Image {
//            val src = ImageDecoder.createSource(buffer)
//            return Image(src, hardware = hardware) {
//                release()
//            }
//        }

        @JvmStatic
        fun create(bitmap: Bitmap): Image? {
            try {
                return Image(null, bitmap.toDrawable(Resources.getSystem()), false)
            } catch (e: Exception) {
                e.printStackTrace()
                return null
            }
        }

        @JvmStatic
        private external fun nativeTexImage(
            bitmap: Bitmap,
            init: Boolean,
            offsetX: Int,
            offsetY: Int,
            width: Int,
            height: Int,
        )
    }
}
