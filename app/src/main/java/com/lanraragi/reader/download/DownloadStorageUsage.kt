package com.lanraragi.reader.download

import com.lanraragi.reader.ServiceRegistry
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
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
    data class Target(val arcid: String, val rootUri: String?, val finished: Boolean, val owner: Long = 0) {
        companion object {
            fun of(info: DownloadInfo) =
                Target(info.arcid, info.downloadRootUri, info.state == DownloadState.FINISH, info.serverProfileId)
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

    /** Empty is zero. Missing, unreadable and failed walks have no measurement. */
    fun directorySize(dir: File, checkActive: () -> Unit = {}): Long? {
        if (!dir.isDirectory || !dir.canRead()) return null
        var bytes = 0L
        for (file in dir.walkTopDown().onFail { _, error -> throw error }.onEnter {
            it.canonicalFile == it.absoluteFile
        }) {
            checkActive()
            if (!file.canRead()) return null
            if (file.isFile && file.canonicalFile == file.absoluteFile) bytes += file.length()
        }
        return bytes
    }

    suspend fun sizeOf(target: Target): Long? = measure(target, false)

    suspend fun measure(target: Target, refresh: Boolean): Long? = try {
        DownloadSizeCache(ServiceRegistry.dataModule.downloadDbRepository).read(target, refresh)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        com.lanraragi.reader.diagnostics.DiagLog.e("DownloadSize", "Cannot measure folder", e)
        null
    }

    data class Summary(val bytes: Long, val unknown: Int)

    suspend fun summary(targets: List<Target>, measure: suspend (Target) -> Long?): Summary {
        var sum = 0L
        var unknown = 0
        for (target in targets.distinctBy { it.arcid }) {
            currentCoroutineContext().ensureActive()
            val bytes = measure(target)
            if (bytes == null) unknown++ else sum += bytes
        }
        return Summary(sum, unknown)
    }
}
