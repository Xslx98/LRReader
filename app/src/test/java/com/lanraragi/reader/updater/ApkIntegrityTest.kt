package com.lanraragi.reader.updater

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Audit 2026-10-04 C46: what the self-update accepts from the release API. */
class ApkIntegrityTest {

    @Test
    fun onlyThisRepositorysReleaseDownloadsAreTrusted() {
        assertTrue(ApkIntegrity.isTrustedUrl("https://github.com/Xslx98/LRReader/releases/download/v1.28.0/LRReader-v1.28.0-arm64.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("http://github.com/Xslx98/LRReader/releases/download/v1/a.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("https://github.com/someone/LRReader/releases/download/v1/a.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("https://evil.example/Xslx98/LRReader/releases/download/v1/a.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("https://github.com.evil.example/Xslx98/LRReader/releases/download/v1/a.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("https://github.com:8443/Xslx98/LRReader/releases/download/v1/a.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("not a url"))
    }

    @Test
    fun theMirrorIsTrustedOnlyOnItsExactHostHttpsAndDirectory() {
        assertTrue(ApkIntegrity.isTrustedUrl("https://dl.xslx.site/lrreader/LRReader-v2.1.0-arm64.apk"))
        assertTrue(ApkIntegrity.isTrustedUrl("https://dl.xslx.site/lrreader/latest.json"))
        assertFalse(ApkIntegrity.isTrustedUrl("http://dl.xslx.site/lrreader/LRReader-v2.1.0-arm64.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("https://dl.xslx.site.evil.com/lrreader/LRReader-v2.1.0-arm64.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("https://evil.dl.xslx.site/lrreader/LRReader-v2.1.0-arm64.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("https://dl.xslx.site/other/LRReader-v2.1.0-arm64.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("https://dl.xslx.site/lrreader-evil/a.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("https://dl.xslx.site/lrreader/../other/a.apk"))
        assertFalse(ApkIntegrity.isTrustedUrl("https://dl.xslx.site/LRReader-v2.1.0-arm64.apk"))
    }

    @Test
    fun onlyASha256DigestCounts() {
        assertTrue(ApkIntegrity.hasSha256("sha256:" + "ab".repeat(32)))
        assertFalse(ApkIntegrity.hasSha256(null))
        assertFalse(ApkIntegrity.hasSha256("sha256:"))
        assertFalse(ApkIntegrity.hasSha256("md5:00"))
    }

    @Test
    fun fileNamesAreReducedToAPlainApkName() {
        assertEquals("LRReader-v1.28.0-arm64.apk", ApkIntegrity.safeFileName("LRReader-v1.28.0-arm64.apk"))
        assertEquals(ApkIntegrity.FALLBACK_NAME, ApkIntegrity.safeFileName("../../shared_prefs/x.apk"))
        assertEquals(ApkIntegrity.FALLBACK_NAME, ApkIntegrity.safeFileName("payload.so"))
        assertEquals(ApkIntegrity.FALLBACK_NAME, ApkIntegrity.safeFileName(null))
    }

    @Test
    fun sizeAndDigestMustMatchAndTheDigestIsRequired() {
        val hex = "ab".repeat(32)
        assertNull(ApkIntegrity.mismatch(10, hex, 10, "sha256:$hex"))
        assertNull(ApkIntegrity.mismatch(10, hex, 10, "SHA256:${hex.uppercase()}"))
        // An unknown size is not checked when the digest matches.
        assertNull(ApkIntegrity.mismatch(10, hex, 0, "sha256:$hex"))
        assertNotNull(ApkIntegrity.mismatch(9, hex, 10, "sha256:$hex"))
        assertNotNull(ApkIntegrity.mismatch(10, hex, 10, "sha256:" + "cd".repeat(32)))
        // Audit 2026-11-30 F-03: no digest, or one in another algorithm, vouches for nothing.
        assertNotNull(ApkIntegrity.mismatch(10, hex, 0, null))
        assertNotNull(ApkIntegrity.mismatch(10, hex, 10, "md5:00"))
        assertNotNull(ApkIntegrity.mismatch(10, hex, 10, "sha256:"))
    }

    @Test
    fun onlyThisRepositorysPagesAreOpenedInTheBrowser() {
        val fallback = "https://github.com/Xslx98/LRReader/releases"
        val page = "https://github.com/Xslx98/LRReader/releases/tag/v2.5.0"
        assertEquals(page, ApkIntegrity.safeReleasePage(page, fallback))
        // Audit 2026-11-30 F-02: a mirror's latest.json must not choose the page.
        assertEquals(fallback, ApkIntegrity.safeReleasePage("https://github.com/someone/LRReader/releases", fallback))
        assertEquals(fallback, ApkIntegrity.safeReleasePage("http://github.com/Xslx98/LRReader/releases", fallback))
        assertEquals(fallback, ApkIntegrity.safeReleasePage("https://github.com.evil.example/Xslx98/LRReader/", fallback))
        assertEquals(fallback, ApkIntegrity.safeReleasePage("https://evil.example/Xslx98/LRReader/", fallback))
        assertEquals(fallback, ApkIntegrity.safeReleasePage("https://github.com:8443/Xslx98/LRReader/releases", fallback))
        assertEquals(fallback, ApkIntegrity.safeReleasePage("intent://scan/#Intent;scheme=zxing;end", fallback))
        assertEquals(fallback, ApkIntegrity.safeReleasePage("file:///sdcard/x.html", fallback))
        assertEquals(fallback, ApkIntegrity.safeReleasePage("", fallback))
        assertEquals(fallback, ApkIntegrity.safeReleasePage(null, fallback))
    }
}
