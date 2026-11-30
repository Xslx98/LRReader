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
 * (audit 2026-09-22 A11).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class TankProgressTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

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
        TankProgress.markPending(ctx, tank, page0 = 49, nowMillis = 2_000)
        TankProgress.markSynced(ctx, tank, 49, nowMillis = 2_500)
        assertEquals(-1, TankProgress.pendingPage0(ctx, tank))
        assertEquals(50, TankProgress.current1(ctx, tank, snapshot))
        assertEquals(49, TankProgress.start0(ctx, tank, snapshot))
        // A fresh fetch after that (another device read on to 70) wins again.
        assertEquals(69, TankProgress.start0(ctx, tank, Server(page1 = 70, readAtMillis = 3_000)))
    }

    @Test
    fun aSuccessfulPutClearsOnlyTheMatchingPendingPage() {
        TankProgress.markPending(ctx, "TANK_1", 10)
        TankProgress.markPending(ctx, "TANK_1", 11)
        TankProgress.markSynced(ctx, "TANK_1", 10)
        assertEquals("a newer page is still pending", 11, TankProgress.pendingPage0(ctx, "TANK_1"))
        TankProgress.markSynced(ctx, "TANK_1", 11)
        assertEquals(-1, TankProgress.pendingPage0(ctx, "TANK_1"))
        assertEquals("the last read page outlives the sync", 11, TankProgress.lastRead(ctx, "TANK_1").page0)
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
        TankProgress.reconcile(ctx, tank, Server(50, 1_000))
        TankProgress.markPending(ctx, tank, page0 = 59, nowMillis = 2_000)
        TankProgress.markSending(ctx, tank, 59)
        TankProgress.markFailed(ctx, tank, "http://a")
        // Another device read on to 80 meanwhile.
        assertEquals(80, TankProgress.current1(ctx, tank, Server(80, 3_000)))
        assertEquals(-1, TankProgress.pendingPage0(ctx, tank))
        assertTrue(TankProgress.pendingEntries(ctx).isEmpty())
    }

    @Test
    fun aFreshServerValueThatDidNotMoveKeepsTheOfflinePage() {
        val tank = "TANK_4"
        TankProgress.reconcile(ctx, tank, Server(50, 1_000))
        TankProgress.markPending(ctx, tank, page0 = 59, nowMillis = 2_000)
        TankProgress.markFailed(ctx, tank, "http://a")
        assertEquals(60, TankProgress.current1(ctx, tank, Server(50, 3_000)))
        assertEquals(listOf(TankProgress.PendingEntry(tank, "http://a", 59)), TankProgress.pendingEntries(ctx))
    }

    @Test
    fun anotherDevicesPageSeenAfterTheLastReadOutranksTheScreensOlderSnapshot() {
        val tank = "TANK_7"
        val detailSnapshot = Server(1, 1_000)
        TankProgress.reconcile(ctx, tank, detailSnapshot)
        TankProgress.markPending(ctx, tank, page0 = 4, nowMillis = 2_000)
        // The outbox fetch at 3_000 saw another device's page 2 and dropped the offline page.
        TankProgress.reconcile(ctx, tank, Server(2, 3_000))
        assertEquals(2, TankProgress.current1(ctx, tank, detailSnapshot))
    }

    @Test
    fun anOldOrOfflineSnapshotSaysNothingAboutThePendingPage() {
        val tank = "TANK_5"
        TankProgress.reconcile(ctx, tank, Server(50, 2_000))
        TankProgress.markPending(ctx, tank, page0 = 59, nowMillis = 3_000)
        // A screen's snapshot from before the known value, and an offline seed.
        TankProgress.reconcile(ctx, tank, Server(10, 1_000))
        TankProgress.reconcile(ctx, tank, Server(10, 0))
        assertEquals(59, TankProgress.pendingPage0(ctx, tank))
    }

    @Test
    fun aSuccessfulPutBecomesTheKnownServerValue() {
        val tank = "TANK_6"
        TankProgress.reconcile(ctx, tank, Server(10, 1_000))
        TankProgress.markPending(ctx, tank, page0 = 49, nowMillis = 2_000)
        TankProgress.markSynced(ctx, tank, 49, nowMillis = 2_500)
        // Offline page after that; the server still holds 50, the page this device synced.
        TankProgress.markPending(ctx, tank, page0 = 59, nowMillis = 3_000)
        TankProgress.reconcile(ctx, tank, Server(50, 4_000))
        assertEquals(59, TankProgress.pendingPage0(ctx, tank))
    }

    @Test
    fun deletingAServerDropsOnlyItsPendingPages() {
        TankProgress.markPending(ctx, "TANK_A", 3)
        TankProgress.markFailed(ctx, "TANK_A", "http://a")
        TankProgress.markPending(ctx, "TANK_B", 4)
        TankProgress.markFailed(ctx, "TANK_B", "http://b")
        TankProgress.dropServer(ctx, "http://a")
        assertEquals(-1, TankProgress.pendingPage0(ctx, "TANK_A"))
        assertEquals(listOf(TankProgress.PendingEntry("TANK_B", "http://b", 4)), TankProgress.pendingEntries(ctx))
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
