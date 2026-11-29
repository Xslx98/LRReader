package com.lanraragi.reader.cover

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.util.Log
import coil3.ImageLoader
import coil3.Uri
import coil3.decode.DataSource
import coil3.decode.ImageSource
import coil3.fetch.FetchResult
import coil3.fetch.Fetcher
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import java.io.ByteArrayOutputStream
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.withContext
import okio.Buffer

/**
 * Long-strip covers (owner decision 2026-11-29). Wraps the network fetch of
 * every cover image: a server thumbnail that [CoverCrop.needsCrop] (a long
 * strip squeezed into the server's 500 x 1000 box, or too narrow to read) is
 * replaced by a card-shaped crop of the original page ([CoverCropPages]).
 * The crop is kept in the disk cache next to the thumbnail, under the
 * request's disk key plus [KEY_SUFFIX], so the page is downloaded once per
 * cover stamp. Any failure (offline, an undecodable page) serves the server
 * thumbnail as before and keeps no crop, so the next load tries again.
 */
class CoverCropFetcher(
    private val data: Uri,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val target: CoverCropTarget,
    private val network: Fetcher,
    private val pages: CoverCropPages,
    private val cropContext: CoroutineContext,
) : Fetcher {

    override suspend fun fetch(): FetchResult? {
        val key = (options.diskCacheKey ?: data.toString()) + KEY_SUFFIX
        readCached(key)?.let { return it }

        val result = network.fetch()
        if (result !is SourceFetchResult) return result
        val thumb = Buffer()
        result.source.use { it.source().readAll(thumb) }
        val passThrough = SourceFetchResult(ImageSource(thumb, options.fileSystem), result.mimeType, result.dataSource)
        if (!options.networkCachePolicy.readEnabled || !needsCrop(thumb)) return passThrough

        val cropped = try {
            val page = pages.load(target)
            withContext(cropContext) { crop(page.bytes, page.topFraction) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "cover crop for $target failed; keeping the thumbnail", e)
            null
        } ?: return passThrough
        writeCached(key, cropped)
        return SourceFetchResult(ImageSource(Buffer().write(cropped), options.fileSystem), MIME_JPEG, DataSource.NETWORK)
    }

    private fun readCached(key: String): FetchResult? {
        if (!options.diskCachePolicy.readEnabled) return null
        val cache = imageLoader.diskCache ?: return null
        val snapshot = cache.openSnapshot(key) ?: return null
        return SourceFetchResult(
            source = ImageSource(snapshot.data, cache.fileSystem, key, snapshot),
            mimeType = MIME_JPEG,
            dataSource = DataSource.DISK,
        )
    }

    private fun writeCached(key: String, bytes: ByteArray) {
        if (!options.diskCachePolicy.writeEnabled) return
        val cache = imageLoader.diskCache ?: return
        val editor = cache.openEditor(key) ?: return
        try {
            cache.fileSystem.write(editor.data) { write(bytes) }
            editor.commit()
        } catch (e: Exception) {
            Log.d(TAG, "cover crop cache write for $key failed", e)
            editor.abort()
        }
    }

    private fun needsCrop(thumb: Buffer): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val bytes = thumb.copy().readByteArray()
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        return CoverCrop.needsCrop(bounds.outWidth, bounds.outHeight)
    }

    /**
     * Wraps [network] for every URI. Crops decode on [cropContext] (the cover
     * decode dispatcher, one at a time) so a screen of long strips never
     * holds several page bitmaps at once.
     */
    class Factory(
        private val network: Fetcher.Factory<Uri>,
        private val pages: CoverCropPages,
        private val cropContext: CoroutineContext,
    ) : Fetcher.Factory<Uri> {
        override fun create(data: Uri, options: Options, imageLoader: ImageLoader): Fetcher? {
            val fetcher = network.create(data, options, imageLoader) ?: return null
            val target = CoverCropTarget.of(data.toString()) ?: return fetcher
            return CoverCropFetcher(data, options, imageLoader, target, fetcher, pages, cropContext)
        }
    }

    companion object {
        const val KEY_SUFFIX = ":crop"
        private const val TAG = "CoverCrop"

        /** Widest crop kept (px): twice the widest cover cell at xxhdpi, no more. */
        const val MAX_WIDTH = 720

        private const val MIME_JPEG = "image/jpeg"
        private const val QUALITY = 90

        /**
         * The card-shaped crop of the page in [bytes] from [topFraction] of
         * its height, downsampled toward [MAX_WIDTH], as JPEG; null when the
         * page cannot be decoded.
         */
        @JvmStatic
        fun crop(bytes: ByteArray, topFraction: Float): ByteArray? {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
            val width = bounds.outWidth
            val height = bounds.outHeight
            if (width <= 0 || height <= 0) return null
            val rows = CoverCrop.rows(width, height, topFraction)
            var sample = 1
            while (width / (sample * 2) >= MAX_WIDTH) sample *= 2
            val decoder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                BitmapRegionDecoder.newInstance(bytes, 0, bytes.size)
            } else {
                @Suppress("DEPRECATION")
                BitmapRegionDecoder.newInstance(bytes, 0, bytes.size, false)
            } ?: return null
            val bitmap = try {
                decoder.decodeRegion(
                    Rect(0, rows.first, width, rows.last + 1),
                    BitmapFactory.Options().apply { inSampleSize = sample },
                )
            } finally {
                decoder.recycle()
            } ?: return null
            return try {
                ByteArrayOutputStream().also { bitmap.compress(Bitmap.CompressFormat.JPEG, QUALITY, it) }.toByteArray()
            } finally {
                bitmap.recycle()
            }
        }
    }
}
