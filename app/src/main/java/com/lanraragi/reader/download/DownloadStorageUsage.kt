package com.lanraragi.reader.download

import com.lanraragi.reader.dao.DownloadInfo
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * Disk space taken by downloads: one download's directory (for "sort by
 * file size") and the total over the download list (Settings → Download).
 *
 * Each download is measured in its own directory, resolved through its
 * `DOWNLOAD_DIRNAME` pointer and root, so rows still under an older
 * download location count too, and stray files in the location do not.
 * Sizes are cached by arcid in [DownloadSizeCache]. Call off the main thread.
 */
object DownloadStorageUsage {

    /** Bytes in all files under [dir]; 0 when it is not a directory. */
    fun directorySize(dir: File): Long {
        if (!dir.isDirectory) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** Cached size of [info]'s download directory; 0 when it has none. */
    suspend fun sizeOf(info: DownloadInfo): Long =
        DownloadSizeCache.get(info.arcid)
            ?: measure(info).also { DownloadSizeCache.put(info.arcid, it) }

    /** Total size of [infos], each arcid counted once. */
    suspend fun total(
        infos: List<DownloadInfo>,
        sizeOf: suspend (DownloadInfo) -> Long = ::sizeOf,
    ): Long {
        var sum = 0L
        val seen = HashSet<String>()
        for (info in infos) {
            if (seen.add(info.arcid)) sum += sizeOf(info).coerceAtLeast(0L)
        }
        return sum
    }

    private suspend fun measure(info: DownloadInfo): Long = try {
        val dir = DownloadDirs.findGalleryDownloadDir(info.arcid, info.downloadRootUri)
        if (dir == null) 0L else directorySize(dir.file)
    } catch (e: CancellationException) {
        throw e
    } catch (ignored: Exception) {
        // An unreadable directory counts as empty rather than failing the sum.
        0L
    }
}
