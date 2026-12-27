package com.lanraragi.reader.cover

import java.io.File
import java.util.Base64
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest

/** Never use an archive identifier or a server URL as a path component. */
internal data class PreviewKey(
    val profile: Long, val source: String, val arcid: String, val page: Int, val revision: String,
) {
    val prefix = "v1:$profile:${source.length}:$source:${arcid.length}:$arcid:"
    val memoryKey = prefix + revision
    val fileName: String get() {
        val hash = MessageDigest.getInstance("SHA-256").digest("v1:$memoryKey:$page".toByteArray())
        return Base64.getUrlEncoder().withoutPadding().encodeToString(hash)
    }
}

/** Private directory containing sampled image renditions only. All operations run on IO.
 * Build the size/LRU index on the first disk operation, never on startup. */
internal class PreviewDiskStore(
    private val root: File,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    @Volatile var epoch = 0L
        private set
    private var bytes = 0L
    private val entries = LinkedHashMap<File, Long>(32, 0.75f, true)
    private var loaded = false

    private fun index() {
        if (loaded) return
        val files = root.walkTopDown().onEnter { !Files.isSymbolicLink(it.toPath()) }
            .filter { it.isFile && !Files.isSymbolicLink(it.toPath()) }
            .map { it to it.lastModified() }.toList().sortedBy { it.second }
        for ((file, _) in files) {
            if (file.name.endsWith(".part") && file.delete()) continue
            val size = file.length()
            entries[file] = size
            bytes += size
        }
        loaded = true
    }

    private fun path(key: PreviewKey) = root.resolve(key.profile.toString()).resolve(key.fileName)

    @Synchronized
    fun read(key: PreviewKey): ByteArray? {
        index()
        val file = path(key)
        val size = entries[file] ?: return null
        if (size !in 1..MAX_ENTRY || file.length() != size || Files.isSymbolicLink(file.toPath())) {
            discard(key)
            return null
        }
        val result = file.inputStream().use { input ->
            ByteArray(size.toInt()).also { java.io.DataInputStream(input).readFully(it) }
        }
        file.setLastModified(clock())
        return result
    }

    @Synchronized
    fun discard(key: PreviewKey) {
        val file = path(key)
        if (file.delete() || !file.exists()) bytes -= entries.remove(file) ?: 0L
    }

    @Synchronized
    fun write(key: PreviewKey, data: ByteArray, generation: Long, limit: Long) {
        if (epoch != generation || data.size.toLong() !in 1..minOf(limit, MAX_ENTRY)) return
        index()
        val target = path(key)
        val dir = requireNotNull(target.parentFile)
        if (Files.isSymbolicLink(dir.toPath()) || (!dir.isDirectory && !dir.mkdirs())) return
        val part = File.createTempFile("thumb", ".part", dir)
        try {
            part.writeBytes(data)
            Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            target.setLastModified(clock())
            bytes += data.size - (entries.put(target, data.size.toLong()) ?: 0L)
            prune(limit)
        } finally {
            part.delete()
        }
    }

    @Synchronized
    fun resize(limit: Long) {
        epoch++
        index()
        prune(limit)
    }

    @Synchronized
    fun clear(profile: Long? = null) {
        epoch++
        index()
        prune(0, profile)
    }

    private fun prune(limit: Long, profile: Long? = null) {
        val iterator = entries.iterator()
        while (iterator.hasNext() && (limit == 0L || bytes > limit)) {
            val (file, size) = iterator.next()
            if (profile != null && file.parentFile?.name != profile.toString()) continue
            if (file.delete() || !file.exists()) {
                bytes -= size
                iterator.remove()
            }
        }
    }

    private companion object {
        const val MAX_ENTRY = 4L * 1024 * 1024
    }
}
