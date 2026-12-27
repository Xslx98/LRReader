package com.lanraragi.reader.download

import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.download.DownloadStorageUsage.Target
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** Measurements belong to a physical directory pointer. No in-memory tier survives a relink. */
internal class DownloadSizeCache(
    private val repo: DownloadDbRepository,
    private val root: (String?) -> File? = { DownloadDirs.resolveRootDir(it)?.file },
    private val walk: suspend (File) -> Long? = { dir ->
        val context = currentCoroutineContext()
        DownloadStorageUsage.directorySize(dir) { context.ensureActive() }
    },
) {
    suspend fun read(target: Target, refresh: Boolean = false): Long? = measurement.withLock {
        val pointer = repo.sizePointer(target.arcid, target.owner, target.rootUri, target.finished) ?: return null
        val name = pointer.dirname?.takeIf(DownloadDirNaming::isSafeName) ?: return null
        val parent = root(target.rootUri)?.canonicalFile ?: return null
        val dir = File(parent, name)
        if (!dir.isDirectory || !dir.canRead() || dir.canonicalFile != dir) return null
        val stamp = dir.lastModified()
        if (!target.finished) {
            val bytes = walk(dir)
            val current = repo.sizePointer(target.arcid, target.owner, target.rootUri, false)
            return bytes.takeIf { current?.generation == pointer.generation && stamp == dir.lastModified() }
        }
        val unchanged = stamp > 0 && pointer.modified == stamp && pointer.measuredPath == dir.path
        if (!refresh && unchanged) {
            pointer.bytes?.let { return it }
        }
        val bytes = walk(dir) ?: return null
        currentCoroutineContext().ensureActive()
        if (stamp != dir.lastModified() || !dir.isDirectory) return null
        pointer.bytes = bytes
        pointer.modified = stamp
        pointer.measuredPath = dir.path
        try {
            bytes.takeIf { repo.publishSize(pointer, target.owner, target.rootUri) }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            com.lanraragi.reader.diagnostics.DiagLog.e("DownloadSize", "Cannot persist measurement", e)
            android.util.Log.e("DownloadSizeCache", "Failed to store directory measurement", e)
            null
        }
    }

    internal companion object {
        val measurement = Mutex()
    }
}
