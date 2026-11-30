package com.lanraragi.reader.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.reading.TankProgress.Local
import com.lanraragi.reader.reading.TankProgress.Server
import org.junit.Assert.assertEquals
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
        TankProgress.markSynced(ctx, tank, 49)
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
