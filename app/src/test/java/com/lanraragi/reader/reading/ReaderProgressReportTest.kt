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
    internal val harness = ReaderServerHarness()

    private val arcid = ReaderServerHarness.arcid(0xa1)
    private val tankId = ReaderServerHarness.tankId(7)
    private var provider: GalleryProvider2? = null

    @After
    fun tearDown() {
        provider?.stop()
    }

    private fun openArchive(): LRRGalleryProvider {
        harness.serveArchive(arcid, pages = 40)
        return harness.start(LRRGalleryProvider(harness.context, arcid, PROFILE)).also { provider = it }
    }

    private fun openTank(profileId: Long = PROFILE): TankGalleryProvider {
        val members = listOf(ReaderServerHarness.arcid(1) to 10, ReaderServerHarness.arcid(2) to 10)
        harness.serveTank(tankId, members)
        val seed = TankSessionSeed(tankId, "Saga", profileId, members.map { TankMemberSeed(it.first, "Volume", it.second) })
        return harness.start(TankGalleryProvider(harness.context, seed)).also { provider = it }
    }

    private fun pendingTankPages() = TankProgress.outboxEntries(harness.context)

    @Test
    fun `a page read in an archive is sent to the server as its 1-based page`() {
        harness.answerProgressWith(200)

        openArchive().onPageRead(4)

        awaitUntil(message = "no progress PUT") { harness.progressPuts().isNotEmpty() }
        assertEquals(listOf("/api/archives/$arcid/progress/5"), harness.progressPuts())
    }

    @Test
    fun `an archive page the server did not take waits in the outbox until a later page gets through`() {
        harness.answerProgressWith(500)
        val provider = openArchive()

        provider.onPageRead(4)

        awaitUntil(message = "the failed page was not queued") { ArchiveProgressOutbox.entries().isNotEmpty() }
        val queued = ArchiveProgressOutbox.entries().single()
        assertEquals(Triple(harness.url, arcid, 4), Triple(queued.baseUrl, queued.arcid, queued.page0))

        harness.answerProgressWith(200)
        provider.onPageRead(5)

        awaitUntil(message = "the later success did not clear the queue") { ArchiveProgressOutbox.entries().isEmpty() }
        assertEquals(
            listOf("/api/archives/$arcid/progress/5", "/api/archives/$arcid/progress/6"),
            harness.progressPuts(),
        )
    }

    @Test
    fun `a page read in a tank is pending while its PUT is out and recorded as held by the server after it`() {
        val answer = harness.holdProgressPuts()
        val provider = openTank()

        provider.onPageRead(12)

        harness.awaitRequest("PUT /api/tankoubons/$tankId/progress/13")
        assertEquals("pending until the server takes it", 12, TankProgress.pendingPage0(harness.context, PROFILE, tankId))
        answer.countDown()

        awaitUntil(message = "the page stayed pending") { TankProgress.pendingPage0(harness.context, PROFILE, tankId) < 0 }
        assertEquals(listOf("/api/tankoubons/$tankId/progress/13"), harness.progressPuts())
        assertEquals(13, TankProgress.known(harness.context, PROFILE, tankId).page1)
        assertEquals(emptyList<TankProgress.PendingEntry>(), pendingTankPages())
    }

    @Test
    fun `the server showing this device's own page in flight does not drop the page read since`() {
        val now = System.currentTimeMillis()
        // The tank was last seen on the server at page 5.
        TankProgress.reconcile(harness.context, PROFILE, tankId, TankProgress.Server(5, now - 60_000))
        val answer = harness.holdProgressPuts()
        val provider = openTank()
        provider.onPageRead(12)
        harness.awaitRequest("PUT /api/tankoubons/$tankId/progress/13")

        // The user reads on while that PUT is out, and another fetch already shows it on the server.
        provider.onPageRead(15)
        TankProgress.reconcile(harness.context, PROFILE, tankId, TankProgress.Server(13, now))

        assertEquals("13 is our own PUT, not another device", 15, TankProgress.pendingPage0(harness.context, PROFILE, tankId))
        answer.countDown()
        awaitUntil(message = "the later page stayed pending") { TankProgress.pendingPage0(harness.context, PROFILE, tankId) < 0 }
        assertEquals(
            listOf("/api/tankoubons/$tankId/progress/13", "/api/tankoubons/$tankId/progress/16"),
            harness.progressPuts(),
        )
    }

    @Test
    fun `a tank page the server did not take is left for the tank outbox`() {
        harness.answerProgressWith(500)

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
        assertEquals(emptyList<String>(), harness.progressPuts())
    }
}
