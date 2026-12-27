package com.lanraragi.reader.reading

import android.content.Context
import com.lanraragi.reader.storage.StorageFile
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.download.DownloadPageRepair
import com.lanraragi.reader.download.DownloadDirs
import com.lanraragi.reader.download.DownloadDirMarker
import com.lanraragi.reader.download.LocalArchiveVerifier
import com.lanraragi.reader.util.ImageMagic
import com.lanraragi.reader.util.suspendRunCatching
import java.io.File

/**
 * Where an archive's pages live on local disk — the one answer both the
 * standalone reader routing ([com.lanraragi.reader.ui.GalleryOpenHelper])
 * and the tank member routing ([TankMemberRouting]) use, so the two session
 * kinds can never disagree about whether a copy is local, complete, or
 * merely pending.
 *
 * Injectable (the companion is the production implementation) so routing
 * decisions can be unit-tested without Room or the download root.
 */
interface DownloadDirResolver {

    /**
     * The local download directory of [archive], or null if it isn't
     * readable offline. A non-null result is an existing `file://`
     * directory that actually contains page images, so callers can route
     * straight to `ACTION_DIR`.
     *
     * Resolution:
     *  1. Primary — [DownloadDirs.findGalleryDownloadDir] maps arcid → the DB
     *     `dirname` under the recorded root. Directories are title-named
     *     (DownloadDirNaming), so the persisted pointer is the only
     *     arcid → directory link; there is no prefix to scan for.
     *  2. Legacy — the pre-W34 app-private, title-named folder.
     */
    suspend fun localDownloadDir(context: Context, archive: Archive): File?

    /**
     * The download directory of an archive that is in the download list but
     * has no page on disk yet, or null when the archive is not being
     * downloaded. The directory may not exist yet; the hybrid page store
     * creates it.
     */
    suspend fun pendingDownloadDir(archive: Archive): File?

    /** A legacy association can supply local pages but cannot authorize new writes. */
    suspend fun hybridDownloadDir(archive: Archive, existing: File?): File? {
        if (archive.serverProfileId <= 0L) return null
        return existing ?: pendingDownloadDir(archive)
    }

    /**
     * A local copy is complete when it holds at least [expectedPages] page
     * images. An unknown server pagecount (<= 0) is treated as complete —
     * we have no basis to second-guess the directory. A copy with a damaged
     * page waiting for its re-download ([DownloadPageRepair]) is not
     * complete: with the network up it opens in hybrid mode, which serves
     * that page from the server.
     */
    fun isLocalCopyComplete(dir: File, expectedPages: Int): Boolean

    companion object : DownloadDirResolver {

        override suspend fun localDownloadDir(context: Context, archive: Archive): File? {
            val owner = ServiceRegistry.dataModule.downloadDbRepository.downloadOwner(archive.arcid)
            if (owner != null && owner != archive.serverProfileId) {
                return verifiedSharedDir(archive, owner)
            }

            return ownDir(context, archive)
        }

        private suspend fun verifiedSharedDir(archive: Archive, owner: Long): File? {
            if (ServiceRegistry.dataModule.downloadDbRepository.getDownloadState(archive.arcid) !=
                com.lanraragi.reader.dao.DownloadState.FINISH
            ) return null
            val dir = DownloadDirs.findGalleryDownloadDir(archive.arcid) ?: return null
            return dir.file.takeIf {
                LocalArchiveVerifier.matchesCopy(it, DownloadDirMarker.read(dir), archive.arcid, owner, archive.pagecount)
            }
        }

        private suspend fun ownDir(context: Context, archive: Archive): File? {
            // 1. Primary resolution.
            existingDir(DownloadDirs.findGalleryDownloadDir(archive.arcid))
                ?.let { primary -> if (hasImageFiles(primary)) return primary }

            // 2. Legacy app-private fallback.
            val title = archive.title.takeIf { it.isNotEmpty() } ?: return null
            val baseDir = File(context.getExternalFilesDir(null), "download")
            val dirName = title.replace(LEGACY_DIR_NAME_ILLEGAL, "_").trim()
            val oldDir = File(baseDir, dirName)
            return if (oldDir.isDirectory && hasImageFiles(oldDir)) oldDir else null
        }

        override suspend fun pendingDownloadDir(archive: Archive): File? {
            // Room lookup, not DownloadManager.getDownloadInfo: this runs on an
            // IO coroutine and the in-memory repository asserts the main thread.
            val tracked = suspendRunCatching {
                val owner = ServiceRegistry.dataModule.downloadDbRepository.downloadOwner(archive.arcid)
                owner != null && owner > 0 && owner == archive.serverProfileId
            }.getOrDefault(false)
            if (!tracked) return null
            return suspendRunCatching {
                // Tracked download: the reader writes pages through into this
                // directory, so it may allocate it ahead of the worker.
                DownloadDirs.allocateGalleryDownloadDir(archive.arcid, archive.title)
            }.getOrNull()?.file
        }

        override fun isLocalCopyComplete(dir: File, expectedPages: Int): Boolean {
            if (DownloadPageRepair.hasPending(dir)) return false
            if (expectedPages <= 0) return true
            return countImageFiles(dir) >= expectedPages
        }

        /**
         * Whether [dir] contains at least one image file, matching against
         * the shared [ImageMagic.SUPPORTED_IMAGE_EXTENSIONS] whitelist so
         * this routing check recognises exactly what the reader's dir lister
         * ([DirImageFiles]) will enumerate.
         */
        fun hasImageFiles(dir: File): Boolean {
            val files = dir.listFiles() ?: return false
            return files.any(::isImageFile)
        }

        /** Count page-image files in [dir] using the same whitelist as [hasImageFiles]. */
        fun countImageFiles(dir: File): Int {
            val files = dir.listFiles() ?: return 0
            return files.count(::isImageFile)
        }

        private fun isImageFile(f: File): Boolean =
            f.isFile && ImageMagic.SUPPORTED_IMAGE_EXTENSIONS.any { f.name.lowercase().endsWith(it) }

        /** The directory [storage] names, or null when it does not exist. */
        private fun existingDir(storage: StorageFile?): File? = storage?.file?.takeIf { it.isDirectory }

        private val LEGACY_DIR_NAME_ILLEGAL = "[\\/:*?\"<>|]".toRegex()
    }
}
