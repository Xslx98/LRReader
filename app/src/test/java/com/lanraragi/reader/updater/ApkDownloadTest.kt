package com.lanraragi.reader.updater

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import com.lanraragi.reader.awaitRequest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer

/**
 * Unit tests for [DownloadProgress] percent math + [ApkDownloader.targetFile] path generation.
 *
 * The actual [ApkDownloader.download] coroutine flow is integration-level (network + Flow +
 * OkHttp + file IO) and is verified manually via smoke testing in Task 7.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class ApkDownloadTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    @After
    fun tearDown() {
        File(context.cacheDir, "updates").deleteRecursively()
    }

    // ── DownloadProgress.percent ──────────────────────────────────────

    @Test
    fun percentZeroWhenTotalUnknown() {
        val p = DownloadProgress.InProgress(bytesDownloaded = 1024, totalBytes = -1)
        assertEquals(0, p.percent)
    }

    @Test
    fun percentZeroWhenTotalZero() {
        val p = DownloadProgress.InProgress(bytesDownloaded = 1024, totalBytes = 0)
        assertEquals(0, p.percent)
    }

    @Test
    fun percentHalfwayThrough() {
        val p = DownloadProgress.InProgress(bytesDownloaded = 5_000_000, totalBytes = 10_000_000)
        assertEquals(50, p.percent)
    }

    @Test
    fun percentFullyDone() {
        val p = DownloadProgress.InProgress(bytesDownloaded = 8_000_000, totalBytes = 8_000_000)
        assertEquals(100, p.percent)
    }

    @Test
    fun percentSmallStart() {
        // Just-started: 256 KB of 8 MB ≈ 3%
        val p = DownloadProgress.InProgress(bytesDownloaded = 256_000, totalBytes = 8_000_000)
        assertEquals(3, p.percent)
    }

    // ── ApkDownloader.targetFile ──────────────────────────────────────

    @Test
    fun targetFilePicksFirstApkAsset() {
        val release = GhRelease(
            tagName = "v1.14.0",
            assets = listOf(
                GhReleaseAsset(name = "checksums.txt"),
                GhReleaseAsset(name = "LRReader-v1.14.0.apk"),
            ),
        )
        val dest = ApkDownloader.targetFile(context, release)
        assertNotNull(dest)
        assertEquals("LRReader-v1.14.0.apk", dest!!.name)
        // Must be under cacheDir/updates/
        assertTrue(
            "expected dest under cacheDir/updates, was ${dest.absolutePath}",
            dest.absolutePath.contains("${File.separator}cache${File.separator}updates${File.separator}"),
        )
    }

    @Test
    fun targetFileCreatesUpdatesSubdir() {
        val release = GhRelease(
            tagName = "v1.14.0",
            assets = listOf(GhReleaseAsset(name = "LRReader-v1.14.0.apk")),
        )
        val dest = ApkDownloader.targetFile(context, release)
        assertNotNull(dest)
        val parent = dest!!.parentFile
        assertNotNull(parent)
        assertTrue("expected ${parent.absolutePath} to exist", parent.exists())
        assertTrue("expected ${parent.absolutePath} to be a directory", parent.isDirectory)
        assertEquals("updates", parent.name)
    }

    @Test
    fun targetFileSanitisesTheNameAndDropsStaleApks() {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        val stale = File(dir, "LRReader-v1.20.0.apk").apply { writeText("old") }
        val release = GhRelease(tagName = "v1.28.0", assets = listOf(GhReleaseAsset(name = "../evil.apk")))

        val dest = ApkDownloader.targetFile(context, release)

        assertEquals(ApkIntegrity.FALLBACK_NAME, dest!!.name)
        assertEquals(dir.canonicalFile, dest.parentFile!!.canonicalFile)
        assertFalse("stale APK must be removed", stale.exists())
    }

    // ── ApkDownloader.download (audit C46) ────────────────────────────

    private fun serve(body: ByteArray): MockWebServer = MockWebServer().apply {
        enqueue(MockResponse().setBody(Buffer().write(body)))
        start()
    }

    private fun sha256(bytes: ByteArray) =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun runDownload(server: MockWebServer, asset: GhReleaseAsset, dest: File): List<DownloadProgress> =
        runBlocking {
            ApkDownloader.download(asset, dest, OkHttpClient(), isTrustedUrl = { true }).toList()
        }.also { server.shutdown() }

    @Test
    fun downloadMatchingSizeAndDigest_succeedsAndKeepsTheFile() {
        val apk = ByteArray(300_000) { it.toByte() }
        val server = serve(apk)
        val dest = File(context.cacheDir, "ok.apk")
        val asset = GhReleaseAsset(
            browserDownloadUrl = server.url("/a.apk").toString(), size = apk.size.toLong(),
            digest = "sha256:${sha256(apk)}",
        )

        val events = runDownload(server, asset, dest)

        assertEquals(DownloadProgress.Success, events.last())
        assertTrue(dest.readBytes().contentEquals(apk))
    }

    @Test
    fun downloadWithWrongDigest_failsAndDeletesTheFile() {
        val apk = ByteArray(1_000) { 7 }
        val server = serve(apk)
        val dest = File(context.cacheDir, "bad.apk")
        val asset = GhReleaseAsset(
            browserDownloadUrl = server.url("/a.apk").toString(), size = apk.size.toLong(),
            digest = "sha256:" + "00".repeat(32),
        )

        val events = runDownload(server, asset, dest)

        assertTrue(events.last() is DownloadProgress.Failed)
        assertFalse(dest.exists())
    }

    @Test
    fun downloadWithWrongSize_failsAndDeletesTheFile() {
        val apk = ByteArray(1_000) { 7 }
        val server = serve(apk)
        val dest = File(context.cacheDir, "short.apk")
        val asset = GhReleaseAsset(
            browserDownloadUrl = server.url("/a.apk").toString(), size = 2_000,
            digest = "sha256:${sha256(apk)}",
        )

        val events = runDownload(server, asset, dest)

        assertTrue(events.last() is DownloadProgress.Failed)
        assertFalse(dest.exists())
    }

    @Test
    fun downloadFromUntrustedUrl_failsWithoutARequest() {
        // A release asset that passes every other check: only its address is wrong.
        val apk = ByteArray(10)
        val server = serve(apk)
        val asset = GhReleaseAsset(
            browserDownloadUrl = server.url("/a.apk").toString(), size = apk.size.toLong(),
            digest = "sha256:${sha256(apk)}",
        )

        val events = runBlocking {
            ApkDownloader.download(asset, File(context.cacheDir, "x.apk"), OkHttpClient()).toList()
        }

        val failed = events.single() as DownloadProgress.Failed
        assertTrue(failed.cause is SecurityException)
        assertEquals(0, server.requestCount)
        server.shutdown()
    }

    // ── mirror → GitHub fallback ──────────────────────────────────────

    private fun downloadWithFallback(asset: GhReleaseAsset, dest: File, fallbackUrl: String) = runBlocking {
        ApkDownloader.download(asset, dest, OkHttpClient(), isTrustedUrl = { true }, fallbackUrl = fallbackUrl).toList()
    }

    @Test
    fun failedFirstDownloadIsRetriedOnceFromTheFallbackWithTheSameChecks() {
        val apk = ByteArray(50_000) { (it % 251).toByte() }
        val server = MockWebServer().apply {
            enqueue(MockResponse().setResponseCode(429))
            enqueue(MockResponse().setBody(Buffer().write(apk)))
            start()
        }
        val dest = File(context.cacheDir, "fallback.apk")
        val asset = GhReleaseAsset(
            browserDownloadUrl = server.url("/mirror/a.apk").toString(),
            size = apk.size.toLong(), digest = "sha256:${sha256(apk)}",
        )

        val events = downloadWithFallback(asset, dest, server.url("/github/a.apk").toString())

        assertEquals(DownloadProgress.Success, events.last())
        assertTrue(events.none { it is DownloadProgress.Failed })
        assertTrue(dest.readBytes().contentEquals(apk))
        assertEquals("/mirror/a.apk", server.awaitRequest().path)
        assertEquals("/github/a.apk", server.awaitRequest().path)
        server.shutdown()
    }

    @Test
    fun aFallbackAddressOutsideTheAllowListIsRefusedWithoutARequest() {
        // The production allow-list. The first address (the mirror) is on it
        // and fails here; the fallback is a local server, which is not.
        val elsewhere = serve(ByteArray(10))
        val dest = File(context.cacheDir, "fallback-untrusted.apk")
        val asset = GhReleaseAsset(
            browserDownloadUrl = "https://dl.xslx.site/lrreader/LRReader-v9.9.9-arm64.apk",
            size = 10, digest = "sha256:${sha256(ByteArray(10))}",
        )
        val mirrorDown = OkHttpClient.Builder()
            .addInterceptor { chain ->
                if (chain.request().url.host == "dl.xslx.site") throw java.io.IOException("mirror down")
                chain.proceed(chain.request())
            }
            .build()

        val events = runBlocking {
            ApkDownloader.download(asset, dest, mirrorDown, fallbackUrl = elsewhere.url("/a.apk").toString()).toList()
        }

        val failed = events.single() as DownloadProgress.Failed
        assertTrue("expected the allow-list refusal, got ${failed.cause}", failed.cause is SecurityException)
        assertEquals(0, elsewhere.requestCount)
        assertFalse(dest.exists())
        elsewhere.shutdown()
    }

    @Test
    fun aTamperedFirstDownloadIsDiscardedAndTheFallbackMustAlsoMatch() {
        val apk = ByteArray(10_000) { 3 }
        val tampered = ByteArray(10_000) { 4 }
        val server = MockWebServer().apply {
            enqueue(MockResponse().setBody(Buffer().write(tampered)))
            enqueue(MockResponse().setBody(Buffer().write(tampered)))
            start()
        }
        val dest = File(context.cacheDir, "tampered.apk")
        val asset = GhReleaseAsset(
            browserDownloadUrl = server.url("/mirror/a.apk").toString(),
            size = apk.size.toLong(), digest = "sha256:${sha256(apk)}",
        )

        val events = downloadWithFallback(asset, dest, server.url("/github/a.apk").toString())

        assertTrue(events.last() is DownloadProgress.Failed)
        assertEquals(2, server.requestCount)
        assertFalse(dest.exists())
        server.shutdown()
    }

    @Test
    fun anAssetWithoutADigestIsRefusedBeforeAnyRequestWhicheverHostServesIt() {
        listOf(
            "https://dl.xslx.site/lrreader/LRReader-v9.9.9-arm64.apk",
            "https://github.com/Xslx98/LRReader/releases/download/v9.9.9/LRReader-v9.9.9-arm64.apk",
        ).forEach { url ->
            val asset = GhReleaseAsset(browserDownloadUrl = url, size = 10)

            val events = runBlocking {
                ApkDownloader.download(asset, File(context.cacheDir, "nodigest-only.apk"), OkHttpClient()).toList()
            }

            val failed = events.single() as DownloadProgress.Failed
            assertTrue("$url: expected a refusal, not a network error: ${failed.cause}", failed.cause is SecurityException)
        }
    }

    @Test
    fun anAssetWithoutADigestIsRefusedOnEveryPathBeforeAnyRequest() {
        val server = serve(ByteArray(2_000) { 9 })
        val dest = File(context.cacheDir, "nodigest.apk")
        // Audit 2026-11-30 F-03: the GitHub fallback is not trusted without a digest either.
        val asset = GhReleaseAsset(
            browserDownloadUrl = "https://dl.xslx.site/lrreader/LRReader-v9.9.9-arm64.apk", size = 2_000,
        )

        val events = downloadWithFallback(asset, dest, server.url("/github/a.apk").toString())

        val failed = events.last() as DownloadProgress.Failed
        assertTrue("expected a refusal, not a network error: ${failed.cause}", failed.cause is SecurityException)
        assertEquals(0, server.requestCount)
        assertFalse(dest.exists())
        server.shutdown()
    }
}
