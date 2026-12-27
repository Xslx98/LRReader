package com.lanraragi.reader.download

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.withLock

/** Short publication lock shared with reader and download writers. No network or decode while held. */
internal object VerifiedReplacement {
    data class Stamp(val length: Long, val modified: Long, val marked: Boolean, val exists: Boolean)
    fun stamp(target: File) =
        Stamp(target.length(), target.lastModified(), DownloadPageRepair.isMarked(target), target.exists())

    @Synchronized
    fun publish(temp: File, target: File, before: Stamp? = null): Boolean =
        (before == null || before == stamp(target)) && temp.renameTo(target)

    suspend fun replace(
        target: File,
        fetch: suspend (File) -> Unit,
        validate: (File) -> Boolean,
        authorized: suspend () -> Boolean,
    ): Boolean {
        val original = stamp(target)
        val dir = requireNotNull(target.parentFile)
        if (Files.isSymbolicLink(target.toPath()) || Files.isSymbolicLink(dir.toPath())) return false
        val parent = dir.canonicalFile
        val staged = File.createTempFile("lrr-repair-", ".tmp", dir)
        try {
            fetch(staged)
            if (!validate(staged)) return false
            val context = kotlin.coroutines.coroutineContext
            return DownloadSizeCache.measurement.withLock {
                DownloadDirs.withStableOwnership {
                    if (dir.canonicalFile != parent || Files.isSymbolicLink(dir.toPath())) return@withStableOwnership false
                    if (!authorized()) return@withStableOwnership false
                    synchronized(this) {
                        context.ensureActive()
                        if (stamp(target) != original || Files.isSymbolicLink(target.toPath())) return@synchronized false
                        Files.move(
                            staged.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING,
                        )
                        DownloadPageRepair.clear(target)
                        true
                    }
                }
            }
        } finally {
            staged.delete()
        }
    }
}
