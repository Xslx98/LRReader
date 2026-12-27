package com.lanraragi.reader.backup

import androidx.core.net.toUri
import com.lanraragi.reader.storage.StorageFile
import com.lanraragi.reader.backup.BackupMerge.Relink
import com.lanraragi.reader.download.DownloadDirMarker

/**
 * Finds backed-up downloads whose files are still on disk (ruling R18: only those
 * come back). Download directories are title-named, so the `.lrr.json` marker in
 * each one is what says which archive it holds.
 *
 * @param listDirs a root URI's child directories as (name, marker arcid or null)
 */
class DownloadRelinker(private val listDirs: (rootUri: String) -> List<Pair<String, String?>>) {

    /** arcid → directory, from every root in [rootUris]; the first root listing an arcid wins. */
    fun index(rootUris: Collection<String>): Map<String, Relink> {
        val found = LinkedHashMap<String, Relink>()
        for (root in rootUris.distinct()) {
            for ((name, arcid) in listDirs(root)) {
                if (arcid != null && arcid !in found) found[arcid] = Relink(root, name)
            }
        }
        return found
    }

    internal fun verified(found: Relink, id: String, owner: Long): Boolean {
        if (!com.lanraragi.reader.download.DownloadDirNaming.isSafeName(found.dirname)) return false
        val root = StorageFile.fromUri(found.rootUri.toUri()) ?: return false
        val dir = root.findFile(found.dirname) ?: return false
        return com.lanraragi.reader.download.LocalArchiveVerifier.matchesCopy(
            dir.file, DownloadDirMarker.read(dir), id, owner, 0
        )
    }

    /** Only newly relinked copies are eligible. Never rewrite an existing local owner's marker. */
    internal fun remapVerified(found: Relink, id: String, source: Long, owner: Long) {
        if (!verified(found, id, source)) return
        val dir = StorageFile.fromUri(found.rootUri.toUri())?.findFile(found.dirname) ?: return
        val marker = DownloadDirMarker.read(dir) ?: return
        val matches = marker.version == DownloadDirMarker.VERSION && marker.arcid == id && marker.serverProfileId == source
        if (matches && !DownloadDirMarker.write(dir, marker.copy(serverProfileId = owner))) {
            android.util.Log.e("DownloadRelinker", "Could not remap a restored directory marker")
        }
    }

    companion object {
        fun onDisk(): DownloadRelinker = DownloadRelinker { rootUri ->
            val root = StorageFile.fromUri(rootUri.toUri())
            root?.listFiles().orEmpty()
                .filter { it.isDirectory && !it.name.startsWith(".") }
                .map { dir -> dir.name to DownloadDirMarker.read(dir)?.arcid }
        }
    }
}
