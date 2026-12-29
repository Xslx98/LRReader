package com.lanraragi.reader.reading

import com.lanraragi.reader.client.api.toHexLower
import com.lanraragi.reader.dao.BookKey
import com.lanraragi.reader.storage.StorageFile
import java.security.MessageDigest

/** Compute on IO from an already available list. No URL, name or credential enters the evidence table. */
internal class DirectionInputs private constructor(
    val source: DirectionSourceKey,
    private val files: Array<StorageFile>,
    private val positions: Map<Int, Int>?,
) {
    fun file(index: Int) = if (positions == null) files.getOrNull(index) else positions[index]?.let(files::get)

    companion object {
        fun owner(origin: String, revision: Long) = digest("owner", origin, revision).digest().toHexLower()

        fun cacheId(profile: Long, origin: String, id: String, revision: Long, paths: Array<String>): String {
            if (profile <= 0 || id.isBlank() || paths.isEmpty()) return id
            return remote(BookKey(profile, false, id), origin, revision, paths).cacheId()
        }

        fun remote(key: BookKey, origin: String, revision: Long, paths: Array<String>): DirectionSourceKey {
            val hash = digest("remote", origin, revision)
            hash.field(key.book)
            for (path in paths) hash.field(path)
            return DirectionSourceKey(key, owner(origin, revision) + "r" + hash.digest().toHexLower(), paths.size)
        }

        fun local(key: BookKey, origin: String, revision: Long, files: Array<StorageFile>, expected: Int): DirectionInputs {
            val names = files.map { it.name }
            val positions = DirImageFiles.numericPageIndices(names)
            val total = DirImageFiles.pageSpaceSize(positions, files.size, expected)
            val hash = digest("local", origin, revision)
            val folder = files.first().file.parentFile
            hash.field(folder?.absolutePath.orEmpty())
            hash.field(folder?.lastModified().toString())
            for (name in names) hash.field(name)
            // Bound stat calls on large directories. Repairs also invalidate the book explicitly.
            for (index in ComicSamples.targets(total, emptySet(), ComicSamples.LIMIT)) {
                val pos = if (positions == null) index else positions[index] ?: continue
                val file = files[pos].file
                hash.field("${file.length()}/${file.lastModified()}")
            }
            val source = DirectionSourceKey(key, owner(origin, revision) + hash.digest().toHexLower(), total)
            return DirectionInputs(source, files, positions)
        }

        private fun digest(kind: String, origin: String, revision: Long) =
            MessageDigest.getInstance("SHA-256").apply {
                field(kind)
                field(origin.trimEnd('/'))
                field(revision.toString())
            }

        private fun MessageDigest.field(value: String) {
            update(value.length.toString().toByteArray())
            update(58.toByte())
            update(value.toByteArray())
        }
    }
}
