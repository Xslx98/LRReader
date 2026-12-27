package com.lanraragi.reader.cover

import android.content.Context
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.client.api.LrrFileListCache
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.download.DownloadDirMarker
import com.lanraragi.reader.download.DownloadDirs
import com.lanraragi.reader.download.DownloadPageRepair
import com.lanraragi.reader.download.LocalArchiveVerifier
import com.lanraragi.reader.storage.StorageFile
import com.lanraragi.reader.util.CacheBudget
import java.io.File
import java.security.MessageDigest

/** One source snapshot shared by the single-book and tank grids. Only cached() runs during binding. */
internal class PreviewBook(
    private val profile: Long,
    private val source: String,
    private val id: String,
    val count: Int,
    private val directory: StorageFile? = null,
    pages: Array<String>? = null,
) {
    private val revision = if (directory != null) {
        val dir = directory.file
        "local:${dir.absolutePath}:${dir.lastModified()}"
    } else {
        val list = pages ?: LrrFileListCache.get(source, id)
        list?.let { fingerprint(it) } ?: "count:$count"
    }
    private val base = PreviewKey(profile, source, id, 0, revision)
    private val keys = java.util.concurrent.ConcurrentHashMap<Int, PreviewKey>()

    fun cached(page: Int) = PageThumbnailCache.get((keys[page] ?: base).memoryKey, page)

    suspend fun fetch(page: Int): Result<android.graphics.Bitmap> {
        val local = pageFile(page)
        val key = if (local == null) base.copy(page = page) else {
            base.copy(page = page, revision = "$revision:${local.name}:${local.length()}:${local.lastModified()}")
        }
        keys[page] = key
        val store = ServiceRegistry.previews
        val limit = store?.limit() ?: 0
        return PageThumbnailRepository.load(key, local, store?.disk, limit)
    }

    // Workers keep extension case and use four digits. Older imports may have eight.
    private val files by lazy {
        directory?.file?.listFiles().orEmpty().mapNotNull { file ->
            val ordinal = file.name.substringBefore('.').toIntOrNull()
            val supported = ".${file.extension.lowercase()}" in com.lanraragi.reader.util.ImageMagic.SUPPORTED_IMAGE_EXTENSIONS
            if (ordinal == null || ordinal !in 1..count || !supported) null else ordinal - 1 to file
        }.groupBy({ it.first }, { it.second })
    }

    private fun pageFile(page: Int): File? {
        val file = files[page]?.singleOrNull() ?: return null
        return file.takeUnless { DownloadPageRepair.isMarked(it) || java.nio.file.Files.isSymbolicLink(it.toPath()) }
    }

    companion object {
        private fun fingerprint(list: Array<String>): String {
            val hash = MessageDigest.getInstance("SHA-256")
            for (path in list) {
                hash.update(path.substringBefore('?').toByteArray())
                hash.update(0)
            }
            return java.util.Base64.getUrlEncoder().encodeToString(hash.digest())
        }

        suspend fun local(profile: Long, source: String, id: String): PreviewBook? {
            val registry = ServiceRegistry.previews ?: return null
            return com.lanraragi.reader.util.suspendRunCatching { registry.local(profile, source, id) }
                .onFailure { android.util.Log.w("PreviewBook", "Unavailable local preview", it) }.getOrNull()
        }
    }
}

internal class PreviewLibrary(private val app: Context) {
    val disk by lazy { PreviewDiskStore(app.cacheDir.resolve("page-previews")) }

    fun limit(request: Int = Settings.getIntFromStr("preview_cache_size", 128)) =
        CacheBudget.previews(app, request.coerceIn(0, 512))

    suspend fun local(profile: Long, source: String, id: String): PreviewBook? {
        val db = ServiceRegistry.dataModule.downloadDbRepository
        val row = db.downloadRowsForMembers(listOf(id)).singleOrNull() ?: return null
        val dir = DownloadDirs.findGalleryDownloadDir(id, row.downloadRootUri) ?: return null
        val marker = DownloadDirMarker.read(dir)
        val owner = row.serverProfileId
        val count = marker?.pagecount ?: row.toArchive().pagecount
        val mismatch = marker != null && (marker.arcid != id || marker.serverProfileId != owner)
        if (count <= 0 || !dir.isDirectory || mismatch) return null
        if (profile != owner && !LocalArchiveVerifier.canShare(id, owner, count)) return null
        return PreviewBook(profile, source, id, count, dir)
    }

    fun clear(profile: Long? = null) {
        PageThumbnailCache.clearCache()
        disk.clear(profile)
    }
}
