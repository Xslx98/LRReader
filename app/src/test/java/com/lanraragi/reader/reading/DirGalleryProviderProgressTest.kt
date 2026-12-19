package com.lanraragi.reader.reading

import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.diagnostics.DiagLog
import com.lanraragi.reader.reading.ReaderServerHarness.Companion.PROFILE
import com.lanraragi.reader.storage.StorageFile
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch

/**
 * Where a downloaded archive opens with the real [DirGalleryProvider]: seeded
 * from the local save and the archive snapshot the caller hands in, then
 * reconciled with the server's progress when the server answers.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class DirGalleryProviderProgressTest {

    @get:Rule
    internal val harness = ReaderServerHarness()

    @get:Rule
    val tmp = TemporaryFolder()

    private val arcid = ReaderServerHarness.arcid(0xd1)
    private var provider: DirGalleryProvider? = null

    @After
    fun tearDown() {
        provider?.stop()
    }

    /** The provider GalleryActivity builds for a download, with the archive snapshot's progress pair. */
    private fun download(progressSnapshot: Int = 0, lastreadSnapshot: Long = 0L): DirGalleryProvider =
        DirGalleryProvider(StorageFile(tmp.root), harness.context, arcid, PROFILE, progressSnapshot, lastreadSnapshot)

    private fun opened(download: DirGalleryProvider): DirGalleryProvider =
        harness.start(download).also { provider = it }

    private fun saveLocally(page: Int, atSeconds: Long) {
        LocalReadingProgress.save(harness.context, arcid, page, atSeconds, PROFILE)
    }

    private fun savedPage(): Int = LocalReadingProgress.load(harness.context, arcid, PROFILE)

    @Test
    fun `with nothing saved locally the snapshot's page is where it opens`() {
        assertEquals(29, download(progressSnapshot = 30, lastreadSnapshot = 5_000).getStartPage())
    }

    @Test
    fun `a snapshot time kept in milliseconds does not beat a newer local save`() {
        val savedAt = 1_700_000_000L
        saveLocally(page = 12, atSeconds = savedAt)

        // Read on the server a day before the local save; an old row holds that time in milliseconds.
        val provider = download(progressSnapshot = 5, lastreadSnapshot = (savedAt - 86_400) * 1_000)

        assertEquals(12, provider.getStartPage())
    }

    @Test
    fun `the server's newer page is taken against the save found at open, not the one the open wrote`() {
        saveLocally(page = 3, atSeconds = 1_000)
        val answer = CountDownLatch(1)
        harness.serveArchive(arcid, pages = 40, progress = 21, lastReadTime = 5_000, metadataGate = answer)
        val provider = opened(download(progressSnapshot = 10, lastreadSnapshot = 2_000))
        assertEquals("seeded from the snapshot", 9, provider.getStartPage())

        // The layout reports the page it opened on: that save carries the current time.
        provider.onPageRead(9)
        provider.flushLocalProgress()
        answer.countDown()

        awaitUntil(message = "the server's page was not taken") { provider.getStartPage() == 20 }
        awaitUntil(message = "the server's page was not saved") { savedPage() == 20 }
    }

    @Test
    fun `a page the user turned to is not replaced by a server answer that comes later`() {
        saveLocally(page = 3, atSeconds = 1_000)
        val answer = CountDownLatch(1)
        harness.serveArchive(arcid, pages = 40, progress = 21, lastReadTime = 5_000, metadataGate = answer)
        val provider = opened(download())

        provider.onUserInteraction()
        provider.onPageRead(7)
        provider.flushLocalProgress()
        answer.countDown()

        // The restore's last statement on this path: after the reconcile and the
        // "saved only when taken" write (DirGalleryProvider.kt:385-402), the branch
        // that does not jump ends with this trace line (:483). A restore that
        // takes nothing has no other effect to wait for: no listener callback,
        // and the start page and the save are what is asserted unchanged below.
        awaitUntil(message = "the restore did not finish") {
            DiagLog.ring.snapshot().any { "dir no jump: resolved=20 navigated=true" in it }
        }
        assertEquals(7, provider.getStartPage())
        assertEquals(7, savedPage())
    }
}
