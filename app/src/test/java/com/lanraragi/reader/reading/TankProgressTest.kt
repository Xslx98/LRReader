package com.lanraragi.reader.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.reading.TankProgress.Local
import com.lanraragi.reader.reading.TankProgress.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Tank current page: the newer of the server snapshot and this device's last
 * read page wins, and a page that never reached the server wins over both
 * (audit 2026-09-22 A11). Everything is kept per server profile.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class TankProgressTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    private companion object {
        const val P = 1L
    }

    @Test
    fun anotherServersLegacyPageCannotSeedAnUnopenedTank() {
        val original = LocalReadingProgress.profileId
        try {
            LocalReadingProgress.profileId = { 1L }
            LocalReadingProgress.save(ctx, "TANK_same", 12, 1, 1)
            assertEquals(0, TankProgress.start0(ctx, 2, "TANK_same", Server(0, 0)))
            assertEquals(12, TankProgress.start0(ctx, 1, "TANK_same", Server(0, 0)))
        } finally {
            LocalReadingProgress.profileId = original
        }
    }

    @Test
    fun serverProgressWinsOverAnOlderLocalPage() {
        // Read to page 57 elsewhere; this device last read page 3, before the fetch.
        assertEquals(57, TankProgress.resolveCurrent1(Local(3, 1_000), -1, Server(57, 2_000), legacyPage0 = 3))
    }

    @Test
    fun aLocalPageReadAfterTheServerSnapshotWins() {
        // The detail screen fetched page 10, then this device read on to page 50.
        assertEquals(50, TankProgress.resolveCurrent1(Local(49, 2_000), -1, Server(10, 1_000), legacyPage0 = 49))
    }

    @Test
    fun anUnsyncedLocalPageWins() {
        assertEquals(81, TankProgress.resolveCurrent1(Local(80, 1_000), 80, Server(57, 2_000), legacyPage0 = 80))
    }

    @Test
    fun withoutServerProgressTheLocalPageIsUsed() {
        assertEquals(13, TankProgress.resolveCurrent1(Local(12, 1_000), -1, Server(0, 2_000), legacyPage0 = 0))
        assertEquals(13, TankProgress.resolveCurrent1(Local(-1, 0), -1, Server(0, 0), legacyPage0 = 12))
        assertEquals(0, TankProgress.resolveCurrent1(Local(-1, 0), -1, Server(0, 0), legacyPage0 = -1))
    }

    @Test
    fun aSnapshotTakenBeforeThisSessionDoesNotRewindTheNextOne() {
        val tank = "TANK_2"
        val snapshot = Server(page1 = 10, readAtMillis = 1_000)
        TankProgress.markPending(ctx, P, tank, page0 = 49, nowMillis = 2_000)
        TankProgress.markSynced(ctx, P, tank, 49, nowMillis = 2_500)
        assertEquals(-1, TankProgress.pendingPage0(ctx, P, tank))
        assertEquals(50, TankProgress.current1(ctx, P, tank, snapshot))
        assertEquals(49, TankProgress.start0(ctx, P, tank, snapshot))
        // A fresh fetch after that (another device read on to 70) wins again.
        assertEquals(69, TankProgress.start0(ctx, P, tank, Server(page1 = 70, readAtMillis = 3_000)))
    }

    @Test
    fun aSuccessfulPutClearsOnlyTheMatchingPendingPage() {
        TankProgress.markPending(ctx, P, "TANK_1", 10)
        TankProgress.markPending(ctx, P, "TANK_1", 11)
        TankProgress.markSynced(ctx, P, "TANK_1", 10)
        assertEquals("a newer page is still pending", 11, TankProgress.pendingPage0(ctx, P, "TANK_1"))
        TankProgress.markSynced(ctx, P, "TANK_1", 11)
        assertEquals(-1, TankProgress.pendingPage0(ctx, P, "TANK_1"))
        assertEquals("the last read page outlives the sync", 11, TankProgress.lastRead(ctx, P, "TANK_1").page0)
    }

    @Test
    fun aPendingPageSurvivesOnlyAServerValueThisDeviceExplains() {
        // Server still holds what this device last knew it held.
        assertTrue(TankProgress.pendingSurvives(59, server1 = 50, known1 = 50, sent1 = IntRange.EMPTY))
        // Server holds a page this device sent whose reply was lost.
        assertTrue(TankProgress.pendingSurvives(62, server1 = 60, known1 = 50, sent1 = 51..63))
        assertTrue(TankProgress.pendingSurvives(59, server1 = 60, known1 = 50, sent1 = IntRange.EMPTY))
        // Another device moved it.
        assertFalse(TankProgress.pendingSurvives(59, server1 = 80, known1 = 50, sent1 = 51..60))
        assertFalse(TankProgress.pendingSurvives(59, server1 = 20, known1 = 50, sent1 = 51..60))
    }

    @Test
    fun aFreshServerValueFromAnotherDeviceDropsTheOfflinePage() {
        val tank = "TANK_3"
        TankProgress.reconcile(ctx, P, tank, Server(50, 1_000))
        TankProgress.markPending(ctx, P, tank, page0 = 59, nowMillis = 2_000)
        TankProgress.markSending(ctx, P, tank, 59)
        TankProgress.markFailed(ctx, P, tank)
        // Another device read on to 80 meanwhile.
        assertEquals(80, TankProgress.current1(ctx, P, tank, Server(80, 3_000)))
        assertEquals(-1, TankProgress.pendingPage0(ctx, P, tank))
        assertTrue(TankProgress.outboxEntries(ctx).isEmpty())
    }

    @Test
    fun aFreshServerValueThatDidNotMoveKeepsTheOfflinePage() {
        val tank = "TANK_4"
        TankProgress.reconcile(ctx, P, tank, Server(50, 1_000))
        TankProgress.markPending(ctx, P, tank, page0 = 59, nowMillis = 2_000)
        TankProgress.markFailed(ctx, P, tank)
        assertEquals(60, TankProgress.current1(ctx, P, tank, Server(50, 3_000)))
        assertEquals(listOf(TankProgress.PendingEntry(P, tank, 59)), TankProgress.outboxEntries(ctx))
    }

    @Test
    fun anotherDevicesPageSeenAfterTheLastReadOutranksTheScreensOlderSnapshot() {
        val tank = "TANK_7"
        val detailSnapshot = Server(1, 1_000)
        TankProgress.reconcile(ctx, P, tank, detailSnapshot)
        TankProgress.markPending(ctx, P, tank, page0 = 4, nowMillis = 2_000)
        // The outbox fetch at 3_000 saw another device's page 2 and dropped the offline page.
        TankProgress.reconcile(ctx, P, tank, Server(2, 3_000))
        assertEquals(2, TankProgress.current1(ctx, P, tank, detailSnapshot))
    }

    @Test
    fun anOldOrOfflineSnapshotSaysNothingAboutThePendingPage() {
        val tank = "TANK_5"
        TankProgress.reconcile(ctx, P, tank, Server(50, 2_000))
        TankProgress.markPending(ctx, P, tank, page0 = 59, nowMillis = 3_000)
        // A screen's snapshot from before the known value, and an offline seed.
        TankProgress.reconcile(ctx, P, tank, Server(10, 1_000))
        TankProgress.reconcile(ctx, P, tank, Server(10, 0))
        assertEquals(59, TankProgress.pendingPage0(ctx, P, tank))
    }

    @Test
    fun aSuccessfulPutBecomesTheKnownServerValue() {
        val tank = "TANK_6"
        TankProgress.reconcile(ctx, P, tank, Server(10, 1_000))
        TankProgress.markPending(ctx, P, tank, page0 = 49, nowMillis = 2_000)
        TankProgress.markSynced(ctx, P, tank, 49, nowMillis = 2_500)
        // Offline page after that; the server still holds 50, the page this device synced.
        TankProgress.markPending(ctx, P, tank, page0 = 59, nowMillis = 3_000)
        TankProgress.reconcile(ctx, P, tank, Server(50, 4_000))
        assertEquals(59, TankProgress.pendingPage0(ctx, P, tank))
    }

    @Test
    fun deletingAProfileDropsOnlyItsPendingPages() {
        TankProgress.markPending(ctx, 1L, "TANK_A", 3)
        TankProgress.markFailed(ctx, 1L, "TANK_A")
        TankProgress.markPending(ctx, 2L, "TANK_B", 4)
        TankProgress.markFailed(ctx, 2L, "TANK_B")
        TankProgress.removeProfile(ctx, 1L)
        assertEquals(-1, TankProgress.pendingPage0(ctx, 1L, "TANK_A"))
        assertEquals(listOf(TankProgress.PendingEntry(2L, "TANK_B", 4)), TankProgress.outboxEntries(ctx))
    }

    @Test
    fun theSameTankIdOnTwoServersIsTwoTanks() {
        TankProgress.markPending(ctx, 1L, "TANK_1", 9, nowMillis = 2_000)
        assertEquals(-1, TankProgress.pendingPage0(ctx, 2L, "TANK_1"))
        assertEquals(TankProgress.Local(-1, 0), TankProgress.lastRead(ctx, 2L, "TANK_1"))
        assertEquals(10, TankProgress.current1(ctx, 1L, "TANK_1", Server(0, 0)))
        assertEquals(0, TankProgress.current1(ctx, 2L, "TANK_1", Server(0, 0)))
    }

    @Test
    fun profileZeroMeansTheActiveProfile() = withActiveProfile(7L) {
        TankProgress.markPending(ctx, 0L, "TANK_1", 9)
        assertEquals(9, TankProgress.pendingPage0(ctx, 7L, "TANK_1"))
    }

    @Test
    fun aPendingPageWithNoKnownServerValueSurvivesAFreshFetch() {
        assertTrue(TankProgress.pendingSurvives(59, server1 = 80, known1 = null, sent1 = IntRange.EMPTY))
        // Left by a version that kept no known value: nothing tells it apart from another device's read.
        TankProgress.markPending(ctx, P, "TANK_8", page0 = 59, nowMillis = 2_000)
        assertEquals(60, TankProgress.current1(ctx, P, "TANK_8", Server(80, 3_000)))
        // The fetch is now the known value: a later move elsewhere does drop it.
        assertEquals(90, TankProgress.current1(ctx, P, "TANK_8", Server(90, 4_000)))
    }

    @Test
    fun aServerThatDoesNotTrackProgressNeverOutranksThisDevicesPage() {
        assertEquals(Server(0, 3_000), TankProgress.fetched(10, 3_000, tracksProgress = false))
        assertEquals(Server(10, 3_000), TankProgress.fetched(10, 3_000, tracksProgress = true))
        val tank = "TANK_9"
        TankProgress.markPending(ctx, P, tank, page0 = 49, nowMillis = 2_000)
        TankProgress.markSynced(ctx, P, tank, 49, nowMillis = 2_500)
        // Fetched after the read, the stale page 10 of a non-tracking server would win.
        assertEquals(50, TankProgress.current1(ctx, P, tank, TankProgress.fetched(10, 3_000, tracksProgress = false)))
    }

    @Test
    fun theOutboxTakesFailedAndOrphanedPagesButNotALiveSessionsFreshOne() {
        TankProgress.markPending(ctx, P, "TANK_LIVE", 3, nowMillis = 1_000_000)
        TankProgress.markPending(ctx, P, "TANK_FAILED", 4, nowMillis = 1_000_000)
        TankProgress.markFailed(ctx, P, "TANK_FAILED")
        TankProgress.markPending(ctx, P, "TANK_ORPHAN", 5, nowMillis = 1_000)
        assertEquals(
            setOf(TankProgress.PendingEntry(P, "TANK_FAILED", 4), TankProgress.PendingEntry(P, "TANK_ORPHAN", 5)),
            TankProgress.outboxEntries(ctx, nowMillis = 1_000_001).toSet(),
        )
        TankProgress.markSending(ctx, P, "TANK_FAILED", 4)
        assertEquals(
            "a PUT going out takes the page back from the outbox",
            listOf(TankProgress.PendingEntry(P, "TANK_ORPHAN", 5)),
            TankProgress.outboxEntries(ctx, nowMillis = 1_000_001),
        )
    }

    @Test
    fun stateFromBeforeTheScopingMovesToTheActiveProfile() = withActiveProfile(7L) {
        ctx.getSharedPreferences("tank_progress_pending", Context.MODE_PRIVATE).edit()
            .putInt("TANK_9", 59)
            .putInt("read_page:TANK_9", 59)
            .putLong("read_at:TANK_9", 2_000L)
            .putInt("known:TANK_9", 50)
            .putLong("known_at:TANK_9", 1_000L)
            .putInt("sent_min:TANK_9", 60)
            .putInt("sent_max:TANK_9", 60)
            .putString("pending_url:TANK_9", "http://a")
            .commit()
        assertEquals(59, TankProgress.pendingPage0(ctx, 7L, "TANK_9"))
        assertEquals(TankProgress.Local(59, 2_000L), TankProgress.lastRead(ctx, 7L, "TANK_9"))
        assertEquals(Server(50, 1_000L), TankProgress.known(ctx, 7L, "TANK_9"))
        assertEquals(-1, TankProgress.pendingPage0(ctx, 8L, "TANK_9"))
        assertEquals(
            "a page pending from before was a PUT that never went through",
            listOf(TankProgress.PendingEntry(7L, "TANK_9", 59)),
            TankProgress.outboxEntries(ctx, nowMillis = 2_001L),
        )
        val keys = ctx.getSharedPreferences("tank_progress_pending", Context.MODE_PRIVATE).all.keys
        assertTrue(keys.toString(), keys.none { it.startsWith("pending_url:") || it == "TANK_9" })
    }

    private fun withActiveProfile(id: Long, block: () -> Unit) {
        val saved = LocalReadingProgress.profileId
        LocalReadingProgress.profileId = { id }
        try {
            block()
        } finally {
            LocalReadingProgress.profileId = saved
        }
    }

    @Test
    fun seedCarriesServerProgressThroughAParcel() {
        val seed = TankSessionSeed(
            "TANK_1", "T", 1L, listOf(TankMemberSeed("a", "A", 3)),
            serverProgress = 57, serverProgressAt = 1_234L,
        )
        val parcel = android.os.Parcel.obtain()
        seed.writeToParcel(parcel, 0)
        parcel.setDataPosition(0)
        val back = TankSessionSeed.CREATOR.createFromParcel(parcel)
        parcel.recycle()
        assertEquals(Server(57, 1_234L), back.server)
        assertEquals("a", back.members.single().arcid)
    }
}
