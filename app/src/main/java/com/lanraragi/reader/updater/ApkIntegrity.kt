package com.lanraragi.reader.updater

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * Checks around the self-update download (audit 2026-10-04 C46). The APK is
 * the one thing the app installs over itself, so nothing about it is taken
 * on trust from the API response:
 *  - it is fetched only from this repository's GitHub release downloads or
 *    the China mirror ([UpdateMirror], which is not trusted either);
 *  - the file name comes from a fixed safe alphabet;
 *  - the downloaded bytes must match the asset's size and SHA-256 digest
 *    as GitHub reports them; an asset without a SHA-256 digest is refused;
 *  - the "open in browser" fallback only ever opens this repository's pages.
 */
internal object ApkIntegrity {
    private const val HOST = "github.com"
    private const val HTTPS_PORT = 443
    private const val REPO_PATH = "/Xslx98/LRReader/"
    private const val PATH_PREFIX = REPO_PATH + "releases/download/"
    private const val SHA256_PREFIX = "sha256:"
    const val FALLBACK_NAME = "LRReader-update.apk"
    private val SAFE_NAME = Regex("""^[A-Za-z0-9._-]{1,100}\.apk$""")

    /**
     * True only for an https URL of a release download of this repository, or
     * of the mirror's `/lrreader/` directory (exact host, no wildcard).
     */
    fun isTrustedUrl(url: String): Boolean {
        val parsed = url.toHttpUrlOrNull() ?: return false
        return isOnGithub(parsed, PATH_PREFIX) || UpdateMirror.isMirrorUrl(url)
    }

    /** An https URL on github.com's default port whose path starts with [pathPrefix]. */
    private fun isOnGithub(url: HttpUrl, pathPrefix: String): Boolean =
        url.isHttps && url.host == HOST && url.port == HTTPS_PORT && url.encodedPath.startsWith(pathPrefix)

    /** Whether [digest] is a SHA-256 digest [mismatch] can check. */
    fun hasSha256(digest: String?): Boolean =
        digest != null && digest.startsWith(SHA256_PREFIX, ignoreCase = true) &&
            digest.length > SHA256_PREFIX.length

    /**
     * [htmlUrl] when it is an https page of this repository on GitHub, else
     * [fallback]. The page is opened in the user's browser, and a mirror's
     * metadata must not pick where that goes.
     */
    fun safeReleasePage(htmlUrl: String?, fallback: String): String {
        val parsed = htmlUrl?.toHttpUrlOrNull() ?: return fallback
        return if (isOnGithub(parsed, REPO_PATH)) parsed.toString() else fallback
    }

    /** [name] when it is a plain `.apk` file name, else [FALLBACK_NAME]. */
    fun safeFileName(name: String?): String =
        if (name != null && SAFE_NAME.matches(name)) name else FALLBACK_NAME

    /**
     * Why the downloaded file must not be installed, or null when it matches.
     * An unknown size (<= 0) is not checked; a missing digest, or one in
     * another algorithm, is a mismatch: there is nothing to vouch for the bytes.
     */
    fun mismatch(bytes: Long, sha256Hex: String, expectedSize: Long, expectedDigest: String?): String? {
        if (expectedSize > 0 && bytes != expectedSize) {
            return "size $bytes != expected $expectedSize"
        }
        if (expectedDigest == null || !hasSha256(expectedDigest)) {
            return "no sha256 digest to check against"
        }
        val expected = expectedDigest.substring(SHA256_PREFIX.length)
        if (!expected.equals(sha256Hex, ignoreCase = true)) {
            return "sha256 $sha256Hex != expected $expected"
        }
        return null
    }
}
