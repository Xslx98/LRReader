package com.lanraragi.reader.cover

import android.content.Context
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.settings.ReadingSettings
import com.lanraragi.reader.client.api.LrrFileListCache
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.download.DownloadDirMarker
import com.lanraragi.reader.download.DownloadDirs
import com.lanraragi.reader.download.DownloadPageRepair
import com.lanraragi.reader.download.LocalArchiveVerifier
import com.lanraragi.reader.storage.StorageFile
import com.lanraragi.reader.util.CacheBudget
import java.io.File
import kotlinx.coroutines.launch
import com.lanraragi.reader.download.PageOrder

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
        val epoch = com.lanraragi.reader.server.ServerSession.accountRevision(profile)
        val list = pages ?: LrrFileListCache.get(source, LrrFileListCache.scope(id, profile, epoch))
        list?.let { PageOrder.fingerprint(it) ?: it.contentHashCode().toString() } ?: "count:$count"
    }
    private val base = PreviewKey(profile, source, id, 0, revision)
    private val keys = java.util.concurrent.ConcurrentHashMap<Int, PreviewKey>()

    fun cached(page: Int) = PageThumbnailCache.get((keys[page] ?: base).memoryKey, page)

    suspend fun fetch(page: Int, offline: Boolean = false): Result<android.graphics.Bitmap> {
        val local = pageFile(page)
        val key = keyFor(page, local)
        keys[page] = key
        val store = ServiceRegistry.previews
        val limit = store?.limit() ?: 0
        val unavailable = offline || (store != null && !ServiceRegistry.networkModule.networkMonitor.isAvailable)
        return PageThumbnailRepository.load(key, local, store?.disk, limit, unavailable)
    }

    // Workers keep extension case and use four digits. Older imports may have eight.
    private fun index() = directory?.file?.listFiles().orEmpty().mapNotNull { file ->
            val ordinal = file.name.substringBefore('.').toIntOrNull()
            val supported = ".${file.extension.lowercase()}" in com.lanraragi.reader.util.ImageMagic.SUPPORTED_IMAGE_EXTENSIONS
            if (ordinal == null || ordinal !in 1..count || !supported) null else ordinal - 1 to file
        }.groupBy({ it.first }, { it.second })

    private var files = index()
    private var stamp = directory?.file?.lastModified()
    init {
        for (page in files.keys) keys[page] = keyFor(page, pageFile(page))
    }

    private fun keyFor(page: Int, file: File?): PreviewKey = if (file == null) base.copy(page = page) else {
        base.copy(page = page, revision = "$revision:${file.name}:${file.length()}:${file.lastModified()}")
    }

    @Synchronized
    private fun pageFile(page: Int): File? {
        val changed = directory?.file?.lastModified()
        if (changed != stamp) {
            files = index()
            stamp = changed
            PageThumbnailCache.invalidate(base)
        }
        val file = files[page]?.singleOrNull() ?: return null
        return file.takeUnless { DownloadPageRepair.isMarked(it) || java.nio.file.Files.isSymbolicLink(it.toPath()) }
    }

    companion object {

        suspend fun openMember(
            member: com.lanraragi.reader.domain.Archive, url: String, offline: Boolean,
        ): PreviewBook {
            val profile = member.serverProfileId
            val id = member.arcid
            local(profile, url, id)?.let { return it }
            val pages = if (offline || profile <= 0L) null else {
                com.lanraragi.reader.util.suspendRunCatching {
                    val conn = com.lanraragi.reader.server.ServerConnections.forProfile(profile)
                    if (conn.baseUrl == url) com.lanraragi.reader.archive.ArchivePageList.load(conn, id) else null
                }.getOrNull()
            }
            return PreviewBook(profile, url, id, member.pagecount, pages = pages)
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

    private val tier by lazy {
        com.lanraragi.reader.module.ClientModule.tieredDiskCacheSize(
            com.lanraragi.framework.util.OSUtils.getTotalMemory(), com.lanraragi.reader.DeviceMemory.isLowRamDevice(),
        )
    }

    fun limit(request: Int = ReadingSettings.previewCacheSize()) =
        CacheBudget.previews(app, request.coerceIn(0, 512), tier)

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

    fun update(size: Int?) = ServiceRegistry.coroutineModule.ioScope.launch {
        try {
            if (size == null) clear() else disk.resize(limit(size))
        } catch (e: Exception) {
            android.util.Log.e("PreviewLibrary", "Cannot update preview storage", e)
            throw e
        }
    }

    fun clear(profile: Long? = null) {
        PageThumbnailCache.clearCache()
        disk.clear(profile)
    }
}
