package com.lanraragi.reader.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.server.OrphanProfileException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * A tank page read offline is pushed once the server is back, to the tank's
 * own server profile, unless the server moved on to a value this device
 * cannot explain (another device read the tank meanwhile).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class TankProgressOutboxTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val puts = mutableListOf<Triple<Long, String, Int>>()
    private var clock = 10_000L

    /** Read [page0] offline on [profileId] after this device last saw the server at [known1]. */
    private fun readOffline(tankId: String, known1: Int, page0: Int, profileId: Long = P) {
        TankProgress.reconcile(ctx, profileId, tankId, TankProgress.Server(known1, 1_000))
        TankProgress.markPending(ctx, profileId, tankId, page0, nowMillis = 2_000)
        TankProgress.markSending(ctx, profileId, tankId, page0)
        TankProgress.markFailed(ctx, profileId, tankId)
    }

    private suspend fun flush(serverPage1: Int) = TankProgressOutbox.flush(
        ctx,
        fetch = { _, _ -> serverPage1 },
        put = { p, t, page -> puts += Triple(p, t, page) },
    )

    @Test
    fun anUnmovedServerGetsTheOfflinePage() = runBlocking {
        readOffline("TANK_1", known1 = 50, page0 = 59)
        TankProgressOutbox.flushOne(ctx, P, "TANK_1", { _, _ -> 50 }, { p, t, page -> puts += Triple(p, t, page) }) {
            clock++
        }
        assertEquals(listOf(Triple(P, "TANK_1", 60)), puts)
        assertEquals(-1, TankProgress.pendingPage0(ctx, P, "TANK_1"))
        assertTrue(TankProgress.outboxEntries(ctx).isEmpty())
    }

    @Test
    fun eachPageGoesToItsOwnProfile() = runBlocking {
        readOffline("TANK_1", known1 = 50, page0 = 59, profileId = 1L)
        readOffline("TANK_1", known1 = 50, page0 = 9, profileId = 2L)
        flush(serverPage1 = 50)
        assertEquals(setOf(Triple(1L, "TANK_1", 60), Triple(2L, "TANK_1", 10)), puts.toSet())
    }

    @Test
    fun aServerMovedByAnotherDeviceKeepsItsPositionAndDropsTheOfflinePage() = runBlocking {
        readOffline("TANK_1", known1 = 50, page0 = 59)
        flush(serverPage1 = 80)
        assertTrue("nothing overwrites the other device's page", puts.isEmpty())
        assertEquals(-1, TankProgress.pendingPage0(ctx, P, "TANK_1"))
    }

    @Test
    fun aPageWhoseReplyWasLostStillCountsAsThisDevices() = runBlocking {
        readOffline("TANK_1", known1 = 50, page0 = 55)
        TankProgress.markPending(ctx, P, "TANK_1", 59, nowMillis = 3_000)
        TankProgress.markSending(ctx, P, "TANK_1", 59)
        TankProgress.markFailed(ctx, P, "TANK_1")
        // The PUT of page 56 landed; only its reply was lost.
        flush(serverPage1 = 56)
        assertEquals(listOf(Triple(P, "TANK_1", 60)), puts)
    }

    @Test
    fun aNetworkFailureKeepsThePageAndAGoneTankOrProfileDropsIt() = runBlocking {
        readOffline("TANK_1", known1 = 50, page0 = 59)
        readOffline("TANK_2", known1 = 50, page0 = 59)
        readOffline("TANK_3", known1 = 50, page0 = 59, profileId = 9L)
        TankProgressOutbox.flush(
            ctx,
            fetch = { p, _ -> if (p == 9L) throw OrphanProfileException(p) else 50 },
            put = { _, t, _ -> if (t == "TANK_2") throw LRRHttpException(404) else throw IOException("down") },
        )
        assertEquals(59, TankProgress.pendingPage0(ctx, P, "TANK_1"))
        assertEquals(
            "still the outbox's after the failed retry",
            listOf(TankProgress.PendingEntry(P, "TANK_1", 59)),
            TankProgress.outboxEntries(ctx),
        )
        assertEquals(-1, TankProgress.pendingPage0(ctx, P, "TANK_2"))
        assertEquals(-1, TankProgress.pendingPage0(ctx, 9L, "TANK_3"))
    }

    @Test
    fun anUnauthorizedServerKeepsThePage() = runBlocking {
        readOffline("TANK_1", known1 = 50, page0 = 59)
        TankProgressOutbox.flush(ctx, fetch = { _, _ -> throw LRRHttpException(401) }, put = { _, _, _ -> })
        assertEquals(59, TankProgress.pendingPage0(ctx, P, "TANK_1"))
    }

    private companion object {
        const val P = 1L
    }
}
