package com.lanraragi.reader.cover

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.util.LruCache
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
import kotlinx.coroutines.sync.withPermit
import okio.Buffer

/**
 * Long-strip covers (owner decision 2026-11-29). Wraps the network fetch of
 * every cover image: a server thumbnail that [CoverCrop.needsCrop] (a long
 * strip squeezed into the server's 500 x 1000 box, or too narrow to read) is
 * replaced by a card-shaped crop of the original page ([CoverCropPages]).
 *
 * The crop is kept in the disk cache under its [CropSource.cacheKey], not
 * under the cover's stamped key, so it outlives cover stamps: a tank's cover
 * is re-checked once per process (audit C38, [TankCoverCacheStamp]), and
 * without this every cold start downloaded and cut the whole page again.
 * - An archive's source is known locally, so its cached crop is served
 *   before any request, offline too.
 * - A tank's thumbnail is fetched first (it may no longer be a long strip);
 *   its source is then resolved (one small tank call when no choice is
 *   remembered) and a cached crop of it is served without the page list or
 *   the page. Within a process a stamped key remembers its source
 *   ([sources]), so a re-bind after memory-cache eviction asks nothing.
 * Any failure (offline, an undecodable page) serves the server thumbnail as
 * before and keeps no crop, so the next load tries again.
 */
class CoverCropFetcher(
    private val data: Uri,
    private val options: Options,
    private val imageLoader: ImageLoader,
    private val target: CoverCropTarget,
    private val network: Fetcher,
    private val pages: CoverCropPages,
    private val cropContext: CoroutineContext,
    private val sources: LruCache<String, String>,
) : Fetcher {

    override suspend fun fetch(): FetchResult? {
        // The stamped key names no server; tank ids can repeat across servers.
        val stampedKey = target.baseUrl + "|" + (options.diskCacheKey ?: data.toString())
        val online = options.networkCachePolicy.readEnabled
        knownCropKey(stampedKey, online)?.let { key -> readCached(key)?.let { return it } }

        val result = network.fetch()
        // Ordinary covers go back untouched (still streamed from Coil's disk
        // cache); only the header is peeked to read the thumbnail's size.
        if (result !is SourceFetchResult || !online) return result
        // The thumbnail holds a disk-cache snapshot or a response body: close
        // it whenever it is not handed back, also on cancellation (a scrolled-
        // away cover) or a throw, or its cache entry stays locked.
        var handedBack = false
        try {
            val crop = if (needsCrop(result.source)) cropOf(stampedKey) else null
            handedBack = crop == null
            return crop ?: result
        } finally {
            if (!handedBack) result.source.close()
        }
    }

    /** This cover's crop, cached or cut now; null (the thumbnail stays) on any failure. */
    private suspend fun cropOf(stampedKey: String): FetchResult? = try {
        val source = pages.resolve(target)
        val crop = pages.cropSlot.withPermit {
            // Another cover may have populated this key while we waited.
            readCached(source.cacheKey) ?: cut(source)?.let { bytes ->
                writeCached(source.cacheKey, bytes)
                SourceFetchResult(ImageSource(Buffer().write(bytes), options.fileSystem), MIME_JPEG, DataSource.NETWORK)
            }
        }
        crop?.also { sources.put(stampedKey, source.cacheKey) }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.d(TAG, "cover crop for $target failed; keeping the thumbnail", e)
        null
    }

    private suspend fun cut(source: CropSource): ByteArray? {
        val page = pages.download(source)
        return withContext(cropContext) { crop(page, source.topFraction) }
    }

    /**
     * The crop key known before any request: an archive's always; a tank's
     * when this process already resolved this stamped key, or, offline, when
     * its source is remembered locally.
     */
    private fun knownCropKey(stampedKey: String, online: Boolean): String? = when {
        !target.isTank -> pages.resolveLocal(target)?.cacheKey
        else -> sources.get(stampedKey) ?: if (online) null else pages.resolveLocal(target)?.cacheKey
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

    private fun needsCrop(thumb: ImageSource): Boolean {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        thumb.source().peek().inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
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
            return CoverCropFetcher(data, options, imageLoader, target, fetcher, pages, cropContext, sources)
        }

        /** Server + stamped cover key -> crop key, for this process (a stamp never outlives it). */
        private val sources = LruCache<String, String>(SOURCES)
    }

    companion object {
        private const val TAG = "CoverCrop"

        /** Remembered stamped keys: a few screens of tank covers. */
        private const val SOURCES = 256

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
