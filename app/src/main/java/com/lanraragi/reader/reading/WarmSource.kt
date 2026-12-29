package com.lanraragi.reader.reading

import com.lanraragi.framework.lib.image.ReaderSampling
import com.lanraragi.reader.storage.StorageFile

/** Exact ordered list, normally the same immutable instance from LrrFileListCache. */
class WarmSource private constructor(
    private val owner: Long,
    private val origin: String,
    private val paths: Array<String>?,
    private val modified: Long,
    private val size: Long,
    private val revision: Long = com.lanraragi.reader.server.ServerSession.accountRevision(owner),
) {
    fun current() = revision == com.lanraragi.reader.server.ServerSession.accountRevision(owner)

    fun matches(other: WarmSource?) = other != null && current() && owner == other.owner && origin == other.origin &&
        revision == other.revision && modified == other.modified && size == other.size &&
             (paths === other.paths || paths.contentEquals(other.paths))

    internal companion object {
        fun remote(
            owner: Long, url: String, paths: Array<String>,
            revision: Long = com.lanraragi.reader.server.ServerSession.accountRevision(owner),
        ) = WarmSource(owner, url.trimEnd('/'), paths, 0, 0, revision)

        fun local(owner: Long, file: StorageFile) =
            WarmSource(owner, file.file.absolutePath, null, file.file.lastModified(), file.length())
    }
}

internal class WarmTarget(val source: WarmSource?, val page: Int, val sampling: ReaderSampling?) {
    fun matches(origin: WarmSource, index: Int, mode: ReaderSampling?) =
        mode != null && page == index && sampling == mode && origin.matches(source)
}
