package com.lanraragi.reader.download

import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File

/**
 * Disk space taken by downloads: one download's directory (for "sort by
 * file size") and the total over the download list (Settings → Download).
 *
 * Each download is measured in its own directory, resolved through its
 * `DOWNLOAD_DIRNAME` pointer and root, so rows still under an older
 * download location count and stray files in the location do not.
 * Finished downloads are cached by arcid in [DownloadSizeCache]; unfinished
 * ones are still growing (worker, reader write-through) and are measured
 * every time. Measuring runs off the main thread.
 */
object DownloadStorageUsage {

    /**
     * What measuring one download needs, copied from the main-thread-owned
     * [DownloadInfo] so the IO side never reads the shared row.
     */
    data class Target(val arcid: String, val rootUri: String?, val finished: Boolean) {
        companion object {
            fun of(info: DownloadInfo) =
                Target(info.arcid, info.downloadRootUri, info.state == DownloadState.FINISH)
        }
    }

    /** One [Target] per arcid in [infos]. Call on the thread that owns the rows. */
    fun snapshot(infos: List<DownloadInfo>): List<Target> =
        infos.distinctBy { it.arcid }.map(Target::of)

    /**
     * When Settings → Download measures the total: each [loadState] change,
     * and again whenever a download's state changes (started, finished,
     * failed or removed). Measure only on [DownloadLoadState.Loaded]: before
     * that the in-memory list is still empty (a process restored straight
     * onto the screen), and "No downloads" would be wrong.
     */
    fun measureTriggers(
        loadState: Flow<DownloadLoadState>,
        downloadStates: Flow<Map<String, DownloadState>>,
    ): Flow<DownloadLoadState> =
        combine(loadState, downloadStates.distinctUntilChanged()) { load, _ -> load }

    /** Bytes in all files under [dir]; 0 when it is not a directory. */
    fun directorySize(dir: File): Long {
        if (!dir.isDirectory) return 0L
        return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** Size of [target]'s download directory; 0 when it has none. */
    suspend fun sizeOf(target: Target): Long {
        if (!target.finished) return measure(target)
        return DownloadSizeCache.get(target.arcid)
            ?: measure(target).also { DownloadSizeCache.put(target.arcid, it) }
    }

    /** Total size of [targets]; [measure] is the per-download size (a seam for tests). */
    suspend fun total(
        targets: List<Target>,
        measure: suspend (Target) -> Long = ::sizeOf,
    ): Long {
        var sum = 0L
        for (target in targets) sum += measure(target)
        return sum
    }

    private suspend fun measure(target: Target): Long = try {
        val dir = DownloadDirs.findGalleryDownloadDir(target.arcid, target.rootUri)
        if (dir == null) 0L else directorySize(dir.file)
    } catch (e: CancellationException) {
        throw e
    } catch (ignored: Exception) {
        // An unreadable directory counts as empty rather than failing the sum.
        0L
    }
}
