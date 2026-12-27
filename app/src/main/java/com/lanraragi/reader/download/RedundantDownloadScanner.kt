package com.lanraragi.reader.download

import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.storage.StorageFile
import android.util.Log
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.settings.DownloadSettings
import com.lanraragi.reader.util.FileUtils
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** A scan is a preview, never authority for a later deletion. */
class RedundantDownloadScanner(private val repo: DownloadDbRepository) {

    class Candidate internal constructor(
        internal val dir: StorageFile,
        internal val root: File,
        internal val marker: DownloadDirMarker?,
        internal val owners: Set<String>,
        internal val modified: Long,
        val unreadable: Boolean,
    ) {
        val name get() = dir.name
        val suggested get() = marker != null && !unreadable
    }

    suspend fun scan(root: StorageFile): List<Candidate> {
        if (Files.isSymbolicLink(root.file.toPath())) throw IOException("Linked download root")
        val validId = Regex("[0-9a-fA-F]{40}")
        val (tracked, pointers) = repo.downloadOwnership()
        val names = pointers.keys.groupBy { key(pointers.getValue(it)) }
        val base = root.file.canonicalFile
        val children = root.listFiles() ?: throw IOException("Cannot list download root")
        return children.mapNotNull { dir ->
            val owners = names[key(dir.name)].orEmpty().toSet()
            if (!safe(base, dir) || owners.any(tracked::contains)) return@mapNotNull null
            val marker = DownloadDirMarker.read(dir)
            if (marker != null && marker.arcid in tracked) return@mapNotNull null
            val unreadable = if (marker == null) {
                markerExists(dir)
            } else {
                marker.version != DownloadDirMarker.VERSION || !validId.matches(marker.arcid)
            }
            Candidate(dir, base, marker, owners, dir.file.lastModified(), unreadable)
        }.sortedBy { it.name }
    }

    /** Null means ownership or contents changed, false means a filesystem failure. */
    internal suspend fun deleteIfUnclaimed(
        item: Candidate,
        currentRoot: () -> StorageFile?,
        inUse: suspend (String) -> Boolean,
    ): Boolean? = DownloadDirs.withStableOwnership {
        val dir = item.dir
        val (tracked, pointers) = repo.downloadOwnership()
        val name = key(item.name)
        val owners = pointers.filterValues { key(it) == name }.keys
        val ids = owners + listOfNotNull(item.marker?.arcid)
        if (item.unreadable || owners != item.owners) return@withStableOwnership null
        if (ids.any { it in tracked || inUse(it) }) return@withStableOwnership null
        val root = currentRoot()?.file ?: return@withStableOwnership null
        if (Files.isSymbolicLink(root.toPath()) || root.canonicalFile != item.root || !safe(item.root, dir)) return@withStableOwnership null
        if (dir.file.lastModified() != item.modified || DownloadDirMarker.read(dir) != item.marker) return@withStableOwnership null
        if (item.marker == null && markerExists(dir)) return@withStableOwnership null
        // Download pages are flat. Never descend into an unexpected tree or a link.
        val files = dir.file.listFiles() ?: return@withStableOwnership false
        if (files.any { !it.isFile || Files.isSymbolicLink(it.toPath()) }) return@withStableOwnership null
        files.filterNot { it.name == DownloadDirMarker.FILE_NAME }.all { it.delete() } &&
            (dir.findFile(DownloadDirMarker.FILE_NAME)?.file?.delete() != false) && dir.file.delete()
    }

    private fun markerExists(dir: StorageFile) =
        Files.exists(dir.subFile(DownloadDirMarker.FILE_NAME).file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)

    // Match both the legacy pointer and its repaired spelling, even before allocation repairs it.
    private fun key(name: String) = FileUtils.sanitizeFilename(name).lowercase()

    fun delete(items: List<Candidate>, report: (Int, Int, Int) -> Unit) {
        ServiceRegistry.coroutineModule.ioScope.launch {
            var deleted = 0
            var failed = 0
            for (item in items) {
                val result = suspendRunCatching {
                    deleteIfUnclaimed(item, DownloadSettings::getDownloadLocation) { id ->
                        withContext(Dispatchers.Main) { ServiceRegistry.dataModule.downloadManager.getDownloadInfo(id) != null }
                    }
                }.getOrElse {
                    Log.e("CleanRedundancy", "Cleanup failed", it)
                    false
                }
                when (result) {
                    true -> deleted++
                    false -> failed++
                    null -> Unit
                }
            }
            withContext(Dispatchers.Main) {
                val skipped = items.size - deleted - failed
                report(deleted, skipped, failed)
            }
        }
    }

    private fun safe(root: File, dir: StorageFile) =
        !dir.name.startsWith(".") && dir.isDirectory && !Files.isSymbolicLink(dir.file.toPath()) &&
            dir.file.canonicalFile.parentFile == root
}
