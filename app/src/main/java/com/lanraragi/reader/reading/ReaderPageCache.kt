package com.lanraragi.reader.reading

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.module.Cacheable
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.reader.storage.StorageFile
import com.lanraragi.reader.client.api.LRRArchiveApi
import com.lanraragi.reader.client.api.LrrFileListCache
import com.lanraragi.reader.client.api.resolvePageUrl
import com.lanraragi.reader.download.DurablePageWrite
import com.lanraragi.reader.util.CacheBudget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.lang.ref.WeakReference

/**
 * Centralized cache management for reader page images.
 *
 * Both [LRRGalleryProvider] (reading session) and detail-page preloading
 * use this object for cache paths, downloads, validation, and eviction,
 * ensuring a single source of truth for the on-disk layout.
 *
 * Also owns a single-entry **decoded-page slot** ([consumeDecodedPage] /
 * private `storeDecodedSlot`): a cross-session in-memory hand-off for a
 * freshly decoded page from the detail-screen warmup to the reader that
 * will open next. Bounded to one entry with a 10-second TTL — the slot
 * is the bridge across an Activity launch, not a general image cache.
 */
object ReaderPageCache : Cacheable, com.lanraragi.framework.util.MemoryTrimmable {

    private const val TAG = "ReaderPageCache"
    private const val CACHE_PARENT = "lrr_pages"
    private const val BUFFER_SIZE = 65536 // 64KB for LAN transfers
    private const val SP_CACHE_ACCESS = "lrr_cache_access"
    /**
     * Floor below which a page file cannot be a real image. Deliberately
     * tiny: blank separator pages stored as 1-bit PNGs or small GIFs are a
     * few dozen to a few hundred bytes, and a 1 KB floor made such archives
     * impossible to download or read. Real corruption is caught by the
     * magic-byte check and the Content-Length match at write time, and
     * files only appear under their final name via an atomic rename.
     */
    const val MIN_IMAGE_SIZE = 16L
    private const val DETAIL_PRELOAD_RADIUS = 1 // Pages before and after the progress page

    /**
     * Major brands of ISO-BMFF image containers the platform decoder can read:
     * AVIF (API 31+) plus HEIF/HEIC (API 28+ = minSdk). All share the "ftyp"
     * box at bytes 4-7 with a 4-char brand at bytes 8-11. Kept in sync with
     * [GalleryProvider2.SUPPORT_IMAGE_EXTENSIONS] (.avif/.heif/.heic) and the
     * download worker's copy in [com.lanraragi.reader.download.LRRDownloadWorker].
     */
    private val ISO_BMFF_IMAGE_BRANDS = setOf(
        "avif", "avis", // AV1 Image File Format (still / sequence), see AVIF_BRANDS
        "heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs", // HEVC-coded
        "mif1", "msf1", // generic HEIF (image / sequence)
    )

    /** The AV1 brands of [ISO_BMFF_IMAGE_BRANDS]; decodable on API 31+ only. */
    private val AVIF_BRANDS = setOf("avif", "avis")

    /**
     * TTL for the decoded-page slot. Long enough to bridge a typical
     * "tap read → reader Activity visible" transition; short enough
     * that a user who backs out of the detail page doesn't leave a
     * decoded image (10–30 MB) sitting in memory indefinitely.
     */
    private const val DECODED_SLOT_TTL_MS = 10_000L

    // ---- Path management ----

    /**
     * `<cacheDir>/lrr_pages` for the application context it was resolved
     * with. `Context.getCacheDir()` checks the directory on disk on every
     * call, a StrictMode disk read when the reader's start() asks for a path
     * on the main thread. Resolved once, off the main thread, by
     * [primeCacheRoot] at boot; a different application context (a new
     * Robolectric test application) resolves it again.
     */
    private class CacheRoot(val app: WeakReference<Context>, val dir: File)

    @Volatile
    private var cacheRoot: CacheRoot? = null

    /** Resolves the cache root now; call it off the main thread (boot housekeeping). */
    fun primeCacheRoot(context: Context) {
        cacheRoot(context)
    }

    private fun cacheRoot(context: Context): File {
        val app = context.applicationContext
        cacheRoot?.let { if (it.app.get() === app) return it.dir }
        return File(app.cacheDir, CACHE_PARENT).also { cacheRoot = CacheRoot(WeakReference(app), it) }
    }

    fun getCacheDir(context: Context, arcId: String): File =
        File(cacheRoot(context), cacheDirName(arcId))

    private fun isIdChar(c: Char): Boolean = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c == '_' || c == '-'

    /**
     * The arcid comes from the server and reaches mkdirs() before any API
     * call validates it (audit C48 / SEC-09): a well-formed id names its
     * directory as before; anything else (`../..`, separators) is replaced
     * by its SHA-1 so it can never leave the cache root.
     */
    internal fun cacheDirName(arcId: String): String =
        if (arcId.isNotEmpty() && arcId.all(::isIdChar)) {
            arcId
        } else {
            java.security.MessageDigest.getInstance("SHA-1")
                .digest(arcId.toByteArray(Charsets.UTF_8))
                .joinToString("") { "%02x".format(it) }
        }

    fun getCacheFile(context: Context, arcId: String, pageIndex: Int): File =
        File(getCacheDir(context, arcId), "page_$pageIndex")

    /**
     * Create the cache directory and `.nomedia` marker if they don't exist,
     * and record the access time for LRU eviction.
     *
     * @return the cache directory
     */
    fun ensureCacheDir(context: Context, arcId: String): File {
        val appContext = context.applicationContext
        val dir = getCacheDir(appContext, arcId)
        if (!dir.exists()) dir.mkdirs()

        val noMedia = File(dir, ".nomedia")
        if (!noMedia.exists()) {
            try { noMedia.createNewFile() } catch (_: IOException) { }
        }

        appContext.getSharedPreferences(SP_CACHE_ACCESS, Context.MODE_PRIVATE)
            .edit {
                putLong(arcId, System.currentTimeMillis())
            }

        return dir
    }

    // ---- Image validation ----

    /**
     * Validate that a file starts with a known image format magic bytes.
     * Supports JPEG, PNG, GIF, WebP, BMP, HEIF, AVIF, JPEG XL.
     */
    fun validateImageFile(file: File): Boolean = detectImageFormat(file) != null

    /**
     * The page format named by [file]'s magic bytes, or null when the file is
     * missing, unreadable or not a known image. A known format is not
     * necessarily decodable on this device; see [PageImageFormat.decodableOn].
     */
    internal fun detectImageFormat(file: File): PageImageFormat? {
        if (!file.exists() || file.length() < 4) return null
        return try {
            FileInputStream(file).use { fis ->
                val header = ByteArray(16)
                val read = fis.read(header)
                val format = if (read < 4) null else imageFormatOf(header, read)
                if (format == null && read >= 4) {
                    Log.w(
                        TAG,
                        String.format(
                            "Unknown image format: %02X %02X %02X %02X",
                            header[0], header[1], header[2], header[3]
                        )
                    )
                }
                format
            }
        } catch (e: IOException) {
            Log.d(TAG, "Validate image file", e)
            null
        }
    }

    @Suppress("CyclomaticComplexMethod")
    private fun imageFormatOf(header: ByteArray, read: Int): PageImageFormat? {
        fun at(i: Int, v: Int) = header[i] == v.toByte()
        fun ascii(i: Int, s: String) = s.indices.all { header[i + it] == s[it].code.toByte() }
        return when {
            // JPEG: FF D8 FF
            at(0, 0xFF) && at(1, 0xD8) && at(2, 0xFF) -> PageImageFormat.JPEG
            // PNG: 89 50 4E 47
            at(0, 0x89) && at(1, 0x50) && at(2, 0x4E) && at(3, 0x47) -> PageImageFormat.PNG
            // GIF: 47 49 46 38
            at(0, 0x47) && at(1, 0x49) && at(2, 0x46) && at(3, 0x38) -> PageImageFormat.GIF
            // WebP: RIFF....WEBP
            read >= 12 && ascii(0, "RIFF") && ascii(8, "WEBP") -> PageImageFormat.WEBP
            // BMP: 42 4D
            at(0, 0x42) && at(1, 0x4D) -> PageImageFormat.BMP
            // ISO-BMFF (AVIF / HEIF / HEIC): "ftyp" at bytes 4-7, 4-char
            // major brand at bytes 8-11. Accept any brand the platform
            // decoder can read so HEIC/HEIF pages — listed as supported
            // page files — are not rejected as "not an image".
            read >= 12 && ascii(4, "ftyp") -> {
                val brand = String(header, 8, 4, Charsets.US_ASCII)
                when (brand) {
                    in AVIF_BRANDS -> PageImageFormat.AVIF
                    in ISO_BMFF_IMAGE_BRANDS -> PageImageFormat.HEIF
                    else -> null
                }
            }
            // JXL naked codestream: FF 0A
            at(0, 0xFF) && at(1, 0x0A) -> PageImageFormat.JXL
            // JXL ISOBMFF container: 00 00 00 0C 4A 58 4C 20 0D 0A 87 0A
            read >= 12 && at(0, 0x00) && at(1, 0x00) && at(2, 0x00) && at(3, 0x0C) &&
                ascii(4, "JXL ") && at(8, 0x0D) && at(9, 0x0A) && at(10, 0x87) && at(11, 0x0A) ->
                PageImageFormat.JXL
            else -> null
        }
    }

    // ---- Atomic download with validation ----

    /** Progress callback for download progress reporting. */
    fun interface ProgressCallback {
        fun onProgress(index: Int, percent: Float)
    }

    /**
     * [downloadToFile] whose HTTP call is cancelled with the calling
     * coroutine: the blocking socket read ignores coroutine cancellation,
     * so a cancelled preload used to finish every page it had started
     * (audit C18). Throws [IOException] when cut off.
     */
    internal fun CoroutineScope.downloadCancellable(
        client: OkHttpClient,
        url: String,
        cacheFile: File,
        pageIndex: Int = 0,
    ) {
        val job = coroutineContext.job
        val callRef = AtomicReference<Call?>()
        // ATOMIC: the watcher's finally runs even if cancellation lands first.
        val watcher = launch(start = CoroutineStart.ATOMIC) {
            try {
                awaitCancellation()
            } finally {
                callRef.get()?.cancel()
            }
        }
        try {
            downloadToFile(client, url, cacheFile, pageIndex, onCallCreated = { call ->
                callRef.set(call)
                // Cancelled before the call existed: the watcher saw null.
                if (!job.isActive) call.cancel()
            })
        } finally {
            watcher.cancel()
        }
    }

    /**
     * Download a URL to [cacheFile] via atomic write (temp → rename) with
     * completeness and image-format validation.
     *
     * Thread-safe for *different* files; caller must handle same-file concurrency
     * (e.g. striped locks in [LRRGalleryProvider]).
     *
     * @param onCallCreated invoked with the underlying [Call] before execution so
     *   callers can sever the request (including an in-flight body stream) from
     *   lifecycle hooks — see LRRGalleryProvider.stop()/onCancelRequest (NET-3).
     * @param durable non-null when [cacheFile] is in a download directory (a
     *   hybrid session, see [HybridPageStore.durableWriteFor]): the write then
     *   gets the worker's guarantees — free-space floor, size cap and fsync
     *   before the rename (audit REL-04). Null for the disposable reader cache.
     * @throws IOException on network error, incomplete download, or invalid image
     */
    @Throws(IOException::class)
    fun downloadToFile(
        client: OkHttpClient,
        url: String,
        cacheFile: File,
        pageIndex: Int = 0,
        progressCallback: ProgressCallback? = null,
        onCallCreated: ((Call) -> Unit)? = null,
        durable: DurablePageWrite? = null,
    ) {
        if (LocalPage.probe(cacheFile)) return

        // Delete any corrupt/tiny cached file before re-downloading
        if (cacheFile.exists()) cacheFile.delete()

        val cacheDir = cacheFile.parentFile ?: throw IOException("No parent directory")
        durable?.checkRoom(cacheDir)
        val tmpFile = File(cacheDir, "${cacheFile.name}.${Thread.currentThread().id}.tmp")
        try {
            // Same as the download worker: images don't compress, and OkHttp's
            // transparent gzip would drop Content-Length, which the
            // completeness check and the progress bar rely on.
            val request = Request.Builder().url(url).get().header("Accept-Encoding", "identity").build()
            val call = client.newCall(request)
            onCallCreated?.invoke(call)
            val (contentLength, totalRead) = fetchToTemp(call, tmpFile, pageIndex, progressCallback, durable)
            val problem = pageProblem(tmpFile, contentLength, totalRead)
            if (problem != null) throw IOException(problem)
            commitTemp(tmpFile, cacheFile)
        } finally {
            if (tmpFile.exists()) tmpFile.delete()
        }
    }

    /** Executes [call] into [tmpFile]; returns (Content-Length, bytes written). */
    @Throws(IOException::class)
    private fun fetchToTemp(
        call: Call,
        tmpFile: File,
        pageIndex: Int,
        progressCallback: ProgressCallback?,
        durable: DurablePageWrite?,
    ): Pair<Long, Long> = call.execute().use { response ->
        if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
        // if/throw, not `?: throw`: detektMain flags every statement
        // after an elvis-Nothing as UnreachableCode.
        val body = response.body
        if (body == null) throw IOException("Empty response body")
        val length = body.contentLength()
        body.byteStream().use { input ->
            FileOutputStream(tmpFile).use { fos ->
                length to copyPage(input, fos, length, pageIndex, progressCallback, durable)
            }
        }
    }

    /** Streams [input] into [fos]; returns the byte count. */
    private fun copyPage(
        input: java.io.InputStream,
        fos: FileOutputStream,
        contentLength: Long,
        pageIndex: Int,
        progressCallback: ProgressCallback?,
        durable: DurablePageWrite?,
    ): Long {
        val buffer = ByteArray(BUFFER_SIZE)
        val throttle = ProgressThrottle()
        var totalRead = 0L
        while (true) {
            val read = input.read(buffer)
            if (read == -1) break
            fos.write(buffer, 0, read)
            totalRead += read
            durable?.checkSize(totalRead)
            if (progressCallback != null && contentLength > 0) {
                val fraction = totalRead.toFloat() / contentLength
                if (throttle.shouldEmit(fraction)) progressCallback.onProgress(pageIndex, fraction)
            }
        }
        // The reader cache is disposable: no fsync, a page torn by an OS
        // crash is just fetched again. A download directory is not — the
        // worker skips any page whose header is valid and a FINISH download
        // is never re-checked, so a page torn after its header would stay
        // broken (audit REL-04).
        durable?.sync(fos)
        return totalRead
    }

    /** Why the fetched temp file is not a usable page, or null when it is. */
    private fun pageProblem(tmpFile: File, contentLength: Long, totalRead: Long): String? = when {
        contentLength > 0 && totalRead != contentLength ->
            "Incomplete download: expected $contentLength bytes, got $totalRead"
        totalRead <= MIN_IMAGE_SIZE -> "Downloaded file too small ($totalRead bytes), likely corrupt"
        !validateImageFile(tmpFile) -> "Downloaded file is not a valid image (bad magic bytes)"
        else -> null
    }

    /** Atomic rename; a concurrent writer that already landed the page counts as success. */
    @Throws(IOException::class)
    private fun commitTemp(tmpFile: File, cacheFile: File) {
        if (!tmpFile.renameTo(cacheFile)) {
            tmpFile.delete()
            if (!LocalPage.probe(cacheFile)) {
                throw IOException("Failed to rename temp file")
            }
        }
    }

    // ---- Cache eviction ----

    /**
     * Evict oldest archive cache directories until total size is within limit.
     * Uses SharedPreferences access time as LRU indicator. The default limit
     * is 500 MB, smaller when the cache quota is ([CacheBudget]).
     */
    fun cleanupOldCaches(context: Context, maxTotalBytes: Long = CacheBudget.readerPages(context)) {
        val appContext = context.applicationContext
        val parentDir = cacheRoot(appContext)
        if (!parentDir.exists() || !parentDir.isDirectory) return

        val archiveDirs = parentDir.listFiles() ?: return
        // Drop access stamps whose directory is gone (the OS clears app
        // caches on its own): the prefs file otherwise grows forever.
        val sp0 = appContext.getSharedPreferences(SP_CACHE_ACCESS, Context.MODE_PRIVATE)
        val present = archiveDirs.mapTo(HashSet()) { it.name }
        val stale = sp0.all.keys.filter { it !in present }
        if (stale.isNotEmpty()) sp0.edit { stale.forEach { remove(it) } }
        if (archiveDirs.isEmpty()) return

        var totalSize: Long = 0
        val dirList = archiveDirs.toMutableList()
        for (dir in dirList) totalSize += getDirSize(dir)

        if (totalSize <= maxTotalBytes) return

        val sp = appContext.getSharedPreferences(SP_CACHE_ACCESS, Context.MODE_PRIVATE)
        dirList.sortWith(Comparator.comparingLong { dir -> sp.getLong(dir.name, 0L) })

        sp.edit {
            for (dir in dirList) {
                if (totalSize <= maxTotalBytes) break
                val dirSize = getDirSize(dir)
                deleteDir(dir)
                remove(dir.name)
                totalSize -= dirSize
                Log.d(TAG, "Evicted cache: ${dir.name} (${dirSize / 1024} KB)")
            }
        }
    }

    /**
     * Deletes every cached page and its access stamp. A profile delete calls
     * it (audit C22): pages are keyed by arcid alone, so the deleted server's
     * cannot be told apart. Deletes the same way [cleanupOldCaches] evicts.
     * Call off the main thread.
     */
    fun clearDiskCache(context: Context) {
        val appContext = context.applicationContext
        cacheRoot(appContext).listFiles()?.forEach { if (it.isDirectory) deleteDir(it) }
        appContext.getSharedPreferences(SP_CACHE_ACCESS, Context.MODE_PRIVATE).edit { clear() }
    }

    private fun getDirSize(dir: File): Long {
        val files = dir.listFiles() ?: return 0
        var size: Long = 0
        for (f in files) size += f.length()
        return size
    }

    private fun deleteDir(dir: File) {
        dir.listFiles()?.forEach { it.delete() }
        dir.delete()
    }

    // ---- Decoded-page slot ----

    private data class DecodedSlot(
        val arcid: String,
        val pageIndex: Int,
        val image: Image,
        val expiresAt: Long,
    )

    private val slotLock = Any()

    /**
     * Single-entry cross-session decoded-page slot. Producer side is
     * the detail-page warmup ([preloadForDetail], and Dir-equivalent
     * paths added later). Consumer is the gallery provider's start()
     * — see [consumeDecodedPage]. Guarded by [slotLock].
     */
    private var decodedSlot: DecodedSlot? = null

    /**
     * In-flight warm jobs keyed by arcid. Lets consumers briefly
     * await a same-arcid warm that started just before they did
     * (the openHelper trigger fires ~70-150ms before the provider's
     * own consumeDecodedPage call, racing the warm's store). One
     * entry per arcid; entries auto-remove themselves on completion
     * via [Job.invokeOnCompletion].
     */
    private val activeWarmups: ConcurrentHashMap<String, Job> = ConcurrentHashMap()

    /**
     * Atomically take ownership of a previously-warmed decoded
     * Image. Returns null if there is no slot, the (arcid,
     * pageIndex) doesn't match, or the slot has aged past
     * [DECODED_SLOT_TTL_MS]. On a hit, the caller is responsible
     * for the eventual `image.recycle()` (typically by handing the
     * Image to `GalleryProvider.notifyPageSucceed(index, image)`,
     * which wraps it in an ImageWrapper that the existing pipeline
     * recycles when refcount drops to zero).
     */
    /**
     * Consume the decoded slot for [arcid]:[pageIndex]. Returns null
     * if the slot is empty, expired, or holds a different
     * (arcid, pageIndex).
     *
     * If [awaitInflightWarmMs] > 0 and a warm targeting [arcid] is
     * still running, this awaits its completion (bounded) before
     * checking the slot. This bridges the openHelper-trigger race
     * where warm and provider start fire concurrently and the
     * provider would otherwise consume before warm has stored.
     * 300ms is the recommended default for Dir/LRR providers — long
     * enough to cover a typical decode (~130-280ms) without making
     * a slow warm worse than skipping it.
     *
     * Order of slot-state checks (intentional): empty → expired →
     * mismatch. Expired is checked before mismatch so a stale slot
     * for a different arcid still gets recycled.
     */
    suspend fun consumeDecodedPage(
        arcid: String,
        pageIndex: Int,
        awaitInflightWarmMs: Long = 0L,
    ): Image? {
        // A slot already holding this page needs no wait for an in-flight warm.
        if (awaitInflightWarmMs > 0L && !hasWarmSlot(arcid, pageIndex)) {
            val warmJob = activeWarmups[arcid]
            if (warmJob != null && warmJob.isActive) {
                Log.i(TAG, "[WARM] consume awaiting in-flight warm arcid=$arcid timeoutMs=$awaitInflightWarmMs")
                val waitStart = System.currentTimeMillis()
                try {
                    withTimeout(awaitInflightWarmMs) { warmJob.join() }
                    Log.i(TAG, "[WARM] consume await completed arcid=$arcid waitedMs=${System.currentTimeMillis() - waitStart}")
                } catch (e: TimeoutCancellationException) {
                    Log.i(TAG, "[WARM] consume await timed out arcid=$arcid waitedMs=${System.currentTimeMillis() - waitStart}")
                }
            }
        }
        synchronized(slotLock) {
            val slot = decodedSlot
            if (slot == null) {
                Log.i(TAG, "[WARM] consume MISS empty arcid=$arcid page=$pageIndex")
                return null
            }
            if (System.currentTimeMillis() > slot.expiresAt) {
                Log.i(
                    TAG,
                    "[WARM] consume MISS expired arcid=$arcid page=$pageIndex " +
                        "have=(${slot.arcid},${slot.pageIndex})"
                )
                slot.image.recycle()
                decodedSlot = null
                return null
            }
            if (slot.arcid != arcid || slot.pageIndex != pageIndex) {
                Log.i(
                    TAG,
                    "[WARM] consume MISS mismatch want=($arcid,$pageIndex) " +
                        "have=(${slot.arcid},${slot.pageIndex})"
                )
                return null
            }
            val ageMs = System.currentTimeMillis() - (slot.expiresAt - DECODED_SLOT_TTL_MS)
            Log.i(TAG, "[WARM] consume HIT arcid=$arcid page=$pageIndex ageMs=$ageMs")
            decodedSlot = null
            return slot.image
        }
    }

    /** True when the slot holds an unexpired decode of [arcid]:[pageIndex]. */
    fun hasWarmSlot(arcid: String, pageIndex: Int): Boolean = synchronized(slotLock) {
        val slot = decodedSlot
        slot != null && slot.arcid == arcid && slot.pageIndex == pageIndex &&
            System.currentTimeMillis() <= slot.expiresAt
    }

    /**
     * Awaits [warm] on behalf of a screen-scoped caller and cancels it when
     * the caller is cancelled first: a warm runs on the app scope, so
     * cancelling only the caller's `join()` left the server extraction,
     * page downloads and decode running after the user left (audit C18).
     */
    suspend fun joinOwned(warm: Job) {
        try {
            warm.join()
        } finally {
            warm.cancel()
        }
    }

    @androidx.annotation.VisibleForTesting
    internal fun storeDecodedSlotForTest(arcid: String, pageIndex: Int, image: Image) =
        storeDecodedSlot(arcid, pageIndex, image)

    @androidx.annotation.VisibleForTesting
    internal fun registerActiveWarmupForTest(arcid: String, job: Job) = registerActiveWarmup(arcid, job)

    /**
     * Park [image] for [arcid]:[pageIndex]. Replaces (and recycles)
     * any previously-stored slot — there is intentionally only one
     * slot to bound memory.
     */
    private fun storeDecodedSlot(arcid: String, pageIndex: Int, image: Image) {
        synchronized(slotLock) {
            val replaced = decodedSlot != null
            decodedSlot?.image?.recycle()
            decodedSlot = DecodedSlot(
                arcid, pageIndex, image,
                System.currentTimeMillis() + DECODED_SLOT_TTL_MS,
            )
            Log.i(TAG, "[WARM] store arcid=$arcid page=$pageIndex replaced=$replaced ttlMs=$DECODED_SLOT_TTL_MS")
        }
    }

    /**
     * [Cacheable] hook — called on profile switch and on global
     * cache-clear. Drops the in-memory slot so a stale decoded page
     * from the previous server profile cannot leak into a reader
     * opened against a different host.
     */
    override fun clearCache() {
        synchronized(slotLock) {
            decodedSlot?.image?.recycle()
            decodedSlot = null
        }
    }

    /** Audit C12: the decoded warm-up slot (10-30 MB) is the first thing to go. */
    override fun onTrimMemory(action: com.lanraragi.framework.util.MemoryTrim.Action) = clearCache()

    // ---- Directory-source warmup ----

    /**
     * Decode-warm the start page of a downloaded archive into the
     * [decodedSlot] slot, in parallel with the user tapping "open
     * reader". By the time `DirGalleryProvider.start()` finishes
     * enumerating files and reaches its consume call, the start page
     * is already a decoded `Image` waiting to be handed to the
     * pipeline.
     *
     * The "start page" here is the locally-stored 0-indexed reading
     * progress for [arcId] — the same value `DirGalleryProvider`
     * eventually settles on after the metadata fetch, modulo a
     * server-progress override that may bump it. If the override
     * picks a different page the slot simply won't match on consume
     * and the regular decode path runs. Numeric-named dirs resolve the
     * page through [DirImageFiles.warmTarget]; a page missing from a
     * partial download skips the warm.
     *
     * Like [preloadForDetail], a warm already running for [arcId] (the
     * detail page's, when the reader opens from it) is awaited first, and
     * the page is not decoded again when the slot already holds it (audit
     * 2026-10-06 C18: the open helper repeated the 10-30 MB decode).
     */
    fun warmDir(
        context: Context,
        arcId: String,
        dir: StorageFile,
        startPageOverride: Int = -1,
    ): Job {
        val previous = activeWarmups[arcId]?.takeIf { it.isActive }
        // CoroutineStart.LAZY so we can publish the Job into
        // activeWarmups *before* it begins running — otherwise a
        // provider racing the launch could observe activeWarmups[arcId]
        // == null and miss the await window.
        val job = ServiceRegistry.coroutineModule.ioScope.launch(start = CoroutineStart.LAZY) {
            val startMs = System.currentTimeMillis()
            Log.i(TAG, "[WARM] warmDir begin arcid=$arcId")
            try {
                previous?.join()
                val files = runInterruptible(Dispatchers.IO) {
                    DirImageFiles.listSorted(dir)
                }
                if (files == null) {
                    Log.i(TAG, "[WARM] warmDir abort listFiles=null arcid=$arcId")
                    return@launch
                }
                if (files.isEmpty()) {
                    Log.i(TAG, "[WARM] warmDir abort empty-dir arcid=$arcId")
                    return@launch
                }
                val requestedPage = if (startPageOverride >= 0) {
                    startPageOverride
                } else {
                    GalleryProvider2.loadReadingProgress(context.applicationContext, arcId)
                }
                // Page-space -> file-position mapping (numeric worker naming).
                // A missing page (partial-download gap) skips the warm outright:
                // decoding files[page] positionally would hand the NEXT page's
                // image to the slot under this page's index, and the provider
                // cache would pin the wrong picture (RD-2).
                val target = DirImageFiles.warmTarget(files.map { it.name }, requestedPage)
                if (target == null) {
                    Log.i(TAG, "[WARM] warmDir skip missing page arcid=$arcId page=$requestedPage")
                    return@launch
                }
                val (publishPage, filePos) = target
                if (hasWarmSlot(arcId, publishPage)) {
                    Log.i(TAG, "[WARM] warmDir slot already warm arcid=$arcId page=$publishPage")
                    return@launch
                }
                val image = withContext(
                    ServiceRegistry.coroutineModule.decoderDispatcher
                ) {
                    DirImageFiles.decode(context.applicationContext, files[filePos])
                }
                if (image != null) {
                    storeDecodedSlot(arcId, publishPage, image)
                    Log.i(
                        TAG,
                        "[WARM] warmDir done arcid=$arcId page=$publishPage " +
                            "elapsedMs=${System.currentTimeMillis() - startMs}"
                    )
                } else {
                    Log.i(TAG, "[WARM] warmDir decode null arcid=$arcId page=$publishPage")
                }
            } catch (e: Exception) {
                Log.w(TAG, "[WARM] warmDir failed for $arcId: ${e.message}")
            }
        }
        registerActiveWarmup(arcId, job)
        job.start()
        return job
    }

    // ---- Detail-page preload ----

    /**
     * Preload pages around [centerPage] from the detail page before the user
     * opens the reader. Downloads `[centerPage-1, centerPage, centerPage+1]`
     * (clamped to valid range) using the same cache directory and file naming
     * as the reader, producing immediate cache hits when the reader opens.
     *
     * A warm already running for [arcId] (the detail page's, when the
     * reader opens from it) is awaited first, and the centre page is not
     * decoded again when the slot already holds it (audit C18: the reader
     * open used to repeat the 10-30 MB decode).
     *
     * @param centerPage 0-indexed reading progress page
     * @return Job that can be cancelled to abort the preload
     */
    fun preloadForDetail(
        context: Context,
        arcId: String,
        serverUrl: String,
        centerPage: Int
    ): Job {
        val previous = activeWarmups[arcId]?.takeIf { it.isActive }
        // CoroutineStart.LAZY so the Job is registered in
        // activeWarmups before it begins running. See [warmDir] for
        // the same pattern.
        val job = ServiceRegistry.coroutineModule.ioScope.launch(start = CoroutineStart.LAZY) {
            try {
            previous?.join()
            val appContext = context.applicationContext
            ensureCacheDir(appContext, arcId)

            val client = ServiceRegistry.networkModule.longReadClient
            // Reuse the file list cache so a re-entry to the same detail
            // page within the cache TTL avoids the /files round-trip.
            val pages = LrrFileListCache.get(serverUrl, arcId) ?: run {
                val fetched = LRRArchiveApi.getFileList(client, serverUrl, arcId)
                LrrFileListCache.put(serverUrl, arcId, fetched)
                fetched
            }
            if (pages.isEmpty()) return@launch

            // Shared page-streaming client (no call cap, no HTTP cache) — see
            // INetworkModule.pageStreamClient for the rationale.
            val pageClient = ServiceRegistry.networkModule.pageStreamClient

            val start = (centerPage - DETAIL_PRELOAD_RADIUS).coerceAtLeast(0)
            val end = (centerPage + DETAIL_PRELOAD_RADIUS).coerceAtMost(pages.size - 1)

            for (pageIndex in start..end) {
                // Left the detail page: stop between pages too (audit C18).
                ensureActive()
                val cacheFile = getCacheFile(appContext, arcId, pageIndex)
                if (!(LocalPage.probe(cacheFile))) {
                    try {
                        val pageUrl = resolvePageUrl(serverUrl, pages[pageIndex])
                        downloadCancellable(pageClient, pageUrl, cacheFile, pageIndex)
                        Log.d(TAG, "Detail preloaded page $pageIndex for $arcId")
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.d(TAG, "Detail preload page $pageIndex failed: ${e.message}")
                        continue
                    }
                }

                // Decode-warm the *center* page only: it's the one the
                // reader will display first, and decoding its neighbours
                // would bloat memory before they're actually visible.
                if (pageIndex == centerPage && hasWarmSlot(arcId, centerPage)) {
                    Log.i(TAG, "[WARM] preloadForDetail slot already warm arcid=$arcId page=$centerPage")
                } else if (pageIndex == centerPage) {
                    val decodeStart = System.currentTimeMillis()
                    try {
                        val decoded = withContext(
                            ServiceRegistry.coroutineModule.decoderDispatcher
                        ) {
                            FileInputStream(cacheFile).use { fis ->
                                Image.decode(fis, false)
                            }
                        }
                        if (decoded != null) {
                            storeDecodedSlot(arcId, centerPage, decoded)
                            Log.i(
                                TAG,
                                "[WARM] preloadForDetail done arcid=$arcId page=$centerPage " +
                                    "decodeMs=${System.currentTimeMillis() - decodeStart}"
                            )
                        } else {
                            Log.i(TAG, "[WARM] preloadForDetail decode null arcid=$arcId page=$centerPage")
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "[WARM] preloadForDetail decode-warm $centerPage failed: ${e.message}")
                    }
                }
            }

            cleanupOldCaches(appContext)
            } catch (e: Exception) {
                Log.d(TAG, "Detail preload failed for $arcId: ${e.message}")
            }
        }
        registerActiveWarmup(arcId, job)
        job.start()
        return job
    }

    /**
     * Publish a warm-up [Job] under [arcid] in [activeWarmups] so
     * concurrent consumers can briefly await its completion. The job
     * removes itself on finish (or cancel) — using `remove(key,
     * value)` so a later same-arcid warm that replaced this entry
     * isn't blown away.
     */
    private fun registerActiveWarmup(arcid: String, job: Job) {
        activeWarmups[arcid] = job
        job.invokeOnCompletion { activeWarmups.remove(arcid, job) }
    }
}
