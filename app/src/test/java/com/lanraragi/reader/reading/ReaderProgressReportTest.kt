package com.lanraragi.reader.reading

import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.reading.ReaderServerHarness.Companion.PROFILE
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A page shown in the reader reaches the server: the real providers report it
 * through [GalleryProvider2.onPageRead] as the server's 1-based page, an
 * archive's through [ArchiveProgressOutbox] and a tank's with the
 * [TankProgress] bookkeeping that [TankProgressOutbox] and the next open read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class ReaderProgressReportTest {

    @get:Rule
    internal val reader = ReaderServerHarness()

    private val arcid = ReaderServerHarness.arcid(0xa1)
    private val tankId = ReaderServerHarness.tankId(7)
    private var provider: GalleryProvider2? = null

    @After
    fun tearDown() {
        provider?.stop()
    }

    private fun openArchive(): LRRGalleryProvider {
        reader.serveArchive(arcid, pages = 40)
        return reader.start(LRRGalleryProvider(reader.context, arcid, PROFILE)).also { provider = it }
    }

    private fun openTank(profileId: Long = PROFILE): TankGalleryProvider {
        val members = listOf(ReaderServerHarness.arcid(1) to 10, ReaderServerHarness.arcid(2) to 10)
        reader.serveTank(tankId, members)
        val seed = TankSessionSeed(tankId, "Saga", profileId, members.map { TankMemberSeed(it.first, "Volume", it.second) })
        return reader.start(TankGalleryProvider(reader.context, seed)).also { provider = it }
    }

    private fun pendingTankPages() = TankProgress.outboxEntries(reader.context)

    @Test
    fun `a page read in an archive is sent to the server as its 1-based page`() {
        reader.answerProgressWith(200)

        openArchive().onPageRead(4)

        awaitUntil(message = "no progress PUT") { reader.progressPuts().isNotEmpty() }
        assertEquals(listOf("/api/archives/$arcid/progress/5"), reader.progressPuts())
    }

    @Test
    fun `an archive page the server did not take waits in the outbox until a later page gets through`() {
        reader.answerProgressWith(500)
        val provider = openArchive()

        provider.onPageRead(4)

        awaitUntil(message = "the failed page was not queued") { ArchiveProgressOutbox.entries().isNotEmpty() }
        val queued = ArchiveProgressOutbox.entries().single()
        assertEquals(Triple(reader.url, arcid, 4), Triple(queued.baseUrl, queued.arcid, queued.page0))

        reader.answerProgressWith(200)
        provider.onPageRead(5)

        awaitUntil(message = "the later success did not clear the queue") { ArchiveProgressOutbox.entries().isEmpty() }
        assertEquals(
            listOf("/api/archives/$arcid/progress/5", "/api/archives/$arcid/progress/6"),
            reader.progressPuts(),
        )
    }

    @Test
    fun `a page read in a tank is sent as the tank's 1-based page and recorded as held by the server`() {
        reader.answerProgressWith(200)
        val provider = openTank()

        provider.onPageRead(12)

        assertEquals("pending until the server takes it", 12, TankProgress.pendingPage0(reader.context, PROFILE, tankId))
        awaitUntil(message = "the page stayed pending") { TankProgress.pendingPage0(reader.context, PROFILE, tankId) < 0 }
        assertEquals(listOf("/api/tankoubons/$tankId/progress/13"), reader.progressPuts())
        assertEquals(13, TankProgress.known(reader.context, PROFILE, tankId).page1)
        assertEquals(emptyList<TankProgress.PendingEntry>(), pendingTankPages())
    }

    @Test
    fun `a tank page the server did not take is left for the tank outbox`() {
        reader.answerProgressWith(500)

        openTank().onPageRead(12)

        awaitUntil(message = "the failed page was not handed to the outbox") { pendingTankPages().isNotEmpty() }
        assertEquals(listOf(TankProgress.PendingEntry(PROFILE, tankId, 12)), pendingTankPages())
    }

    @Test
    fun `a tank page read with no server to report to is left for the tank outbox`() {
        // The tank's source profile is gone: there is no URL to send the page to.
        val orphan = 99L

        openTank(profileId = orphan).onPageRead(3)

        awaitUntil(message = "the page was not handed to the outbox") { pendingTankPages().isNotEmpty() }
        assertEquals(listOf(TankProgress.PendingEntry(orphan, tankId, 3)), pendingTankPages())
        assertEquals(emptyList<String>(), reader.progressPuts())
    }
}
