package com.lanraragi.reader.download

import java.io.File
import java.security.MessageDigest
import java.util.Base64

/** Persist only the ordinal identities. Never record hosts, signed URLs, headers or query credentials. */
internal object PageOrder {
    fun fingerprint(paths: Array<String>): String? {
        if (paths.isEmpty()) return null
        val hash = MessageDigest.getInstance("SHA-256")
        val seen = HashSet<String>()
        for (url in paths) {
            val identity = identity(url) ?: return null
            if (!seen.add(identity)) return null
            hash.update(identity.toByteArray())
            hash.update(0)
        }
        return "v1:" + Base64.getUrlEncoder().withoutPadding().encodeToString(hash.digest())
    }

    private fun identity(url: String): String? {
        val path = url.substringBefore('#')
        val params = path.substringAfter('?', "").split('&').filter { it.startsWith("path=") }
        val name = if (params.isEmpty()) {
            path.substringBefore('?').substringAfter("://").let {
                if ("://" in path) it.substringAfter('/', "") else it
            }.takeIf { it.substringAfterLast('/').contains('.') }
        } else params.singleOrNull()?.removePrefix("path=")
        return name?.takeIf { it.isNotBlank() && '\u0000' !in it }
    }

    fun forDownload(
        dir: File, prior: DownloadDirMarker?, current: DownloadDirMarker, paths: Array<String>,
    ): DownloadDirMarker {
        val order = fingerprint(paths)
        val safe = when {
            prior == null -> dir.listFiles()?.all { it.name == ".nomedia" } == true
            prior.serverProfileId != current.serverProfileId || prior.arcid != current.arcid -> false
            else -> prior.pageOrder == order
        }
        return current.copy(pageOrder = order.takeIf { safe })
    }
}
