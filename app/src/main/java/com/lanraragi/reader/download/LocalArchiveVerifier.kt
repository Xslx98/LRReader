package com.lanraragi.reader.download

import com.lanraragi.reader.util.ImageMagic
import java.io.File

/**
 * Offline completeness check for an already-downloaded archive directory.
 *
 * Used by [LRRDownloadWorker] when the page-list fetch fails: if every page
 * the last-known metadata promises is present and valid on disk, the run is
 * reported as finished instead of failed, so an unreachable source profile
 * (the WAN endpoint of a server also reachable via LAN, or a server that is
 * simply offline) cannot flip a completed download to FAILED.
 */
object LocalArchiveVerifier {

    internal suspend fun canShare(
        id: String, owner: Long, expected: Int,
        io: kotlinx.coroutines.CoroutineDispatcher = kotlinx.coroutines.Dispatchers.IO,
    ): Boolean =
        kotlinx.coroutines.withContext(io) {
            val repo = com.lanraragi.reader.ServiceRegistry.dataModule.downloadDbRepository
            if (repo.getDownloadState(id) != com.lanraragi.reader.dao.DownloadState.FINISH) return@withContext false
            val dir = DownloadDirs.findGalleryDownloadDir(id) ?: return@withContext false
            matchesCopy(dir.file, DownloadDirMarker.read(dir), id, owner, expected)
        }

    internal fun matchesCopy(
        dir: File, marker: DownloadDirMarker?, id: String, owner: Long, expected: Int,
    ): Boolean {
        if (owner <= 0 || marker?.arcid != id || marker.serverProfileId != owner) return false
        val pages = marker.pagecount ?: return false
        if (pages <= 0 || (expected > 0 && pages != expected)) return false
        val count = dir.listFiles()?.count { file ->
            file.isFile && ImageMagic.SUPPORTED_IMAGE_EXTENSIONS.any { file.name.lowercase().endsWith(it) }
        }
        return count == pages && !DownloadPageRepair.hasPending(dir) && isComplete(dir, pages)
    }

    /**
     * True when [dir] holds a valid image for every page `1..pagecount`.
     *
     * The worker stores pages as `"%04d<ext>"` ([LRRDownloadWorker.getExtension]
     * keeps the dot), but the extension is unknown offline — any non-`.tmp`
     * file whose leading digits parse to the page number counts as that
     * page's candidate. A candidate is valid when it meets [minSizeBytes]
     * (mirrors the worker's resume skip), passes [validate] and is not
     * marked for a re-download ([DownloadPageRepair], audit 2026-10-06e P4-d).
     */
    fun isComplete(
        dir: File?,
        pagecount: Int,
        minSizeBytes: Long = ImageMagic.MIN_IMAGE_SIZE,
        validate: (File) -> Boolean = ImageMagic::isImage,
    ): Boolean {
        if (dir == null || pagecount <= 0 || !dir.isDirectory) return false
        val files = dir.listFiles() ?: return false
        val candidates = HashMap<Int, MutableList<File>>()
        for (f in files) {
            if (!f.isFile || f.name.endsWith(".tmp") || DownloadPageRepair.isMarker(f)) continue
            val dot = f.name.indexOf('.')
            if (dot <= 0) continue
            val page = f.name.substring(0, dot).toIntOrNull() ?: continue
            candidates.getOrPut(page) { mutableListOf() }.add(f)
        }
        return (1..pagecount).all { page ->
            candidates[page].orEmpty().any {
                it.length() >= minSizeBytes && validate(it) && !DownloadPageRepair.isMarked(it)
            }
        }
    }
}
