package com.lanraragi.reader.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.client.api.LRRHttpException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

/**
 * A tank page read offline is pushed once the server is back, unless the
 * server moved on to a value this device cannot explain (another device read
 * the tank meanwhile).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class TankProgressOutboxTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val base = "http://192.168.1.10:3000"
    private val puts = mutableListOf<Triple<String, String, Int>>()
    private var clock = 10_000L

    /** Read [page0] offline after this device last saw the server at [known1]. */
    private fun readOffline(tankId: String, known1: Int, page0: Int) {
        TankProgress.reconcile(ctx, tankId, TankProgress.Server(known1, 1_000))
        TankProgress.markPending(ctx, tankId, page0, nowMillis = 2_000)
        TankProgress.markSending(ctx, tankId, page0)
        TankProgress.markFailed(ctx, tankId, base)
    }

    private suspend fun flush(serverPage1: Int) = TankProgressOutbox.flush(
        ctx,
        fetch = { _, _ -> serverPage1 },
        put = { b, t, p -> puts += Triple(b, t, p) },
    )

    @Test
    fun anUnmovedServerGetsTheOfflinePage() = runBlocking {
        readOffline("TANK_1", known1 = 50, page0 = 59)
        TankProgressOutbox.flushOne(ctx, base, "TANK_1", { _, _ -> 50 }, { b, t, p -> puts += Triple(b, t, p) }) {
            clock++
        }
        assertEquals(listOf(Triple(base, "TANK_1", 60)), puts)
        assertEquals(-1, TankProgress.pendingPage0(ctx, "TANK_1"))
        assertTrue(TankProgress.pendingEntries(ctx).isEmpty())
    }

    @Test
    fun aServerMovedByAnotherDeviceKeepsItsPositionAndDropsTheOfflinePage() = runBlocking {
        readOffline("TANK_1", known1 = 50, page0 = 59)
        flush(serverPage1 = 80)
        assertTrue("nothing overwrites the other device's page", puts.isEmpty())
        assertEquals(-1, TankProgress.pendingPage0(ctx, "TANK_1"))
    }

    @Test
    fun aPageWhoseReplyWasLostStillCountsAsThisDevices() = runBlocking {
        readOffline("TANK_1", known1 = 50, page0 = 55)
        TankProgress.markPending(ctx, "TANK_1", 59, nowMillis = 3_000)
        TankProgress.markSending(ctx, "TANK_1", 59)
        // The PUT of page 56 landed; only its reply was lost.
        flush(serverPage1 = 56)
        assertEquals(listOf(Triple(base, "TANK_1", 60)), puts)
    }

    @Test
    fun aNetworkFailureKeepsThePageAndAGoneTankDropsIt() = runBlocking {
        readOffline("TANK_1", known1 = 50, page0 = 59)
        readOffline("TANK_2", known1 = 50, page0 = 59)
        TankProgressOutbox.flush(
            ctx,
            fetch = { _, _ -> 50 },
            put = { _, t, _ -> if (t == "TANK_2") throw LRRHttpException(404) else throw IOException("down") },
        )
        assertEquals(59, TankProgress.pendingPage0(ctx, "TANK_1"))
        assertEquals(-1, TankProgress.pendingPage0(ctx, "TANK_2"))
    }

    @Test
    fun anUnauthorizedServerKeepsThePage() = runBlocking {
        readOffline("TANK_1", known1 = 50, page0 = 59)
        TankProgressOutbox.flush(ctx, fetch = { _, _ -> throw LRRHttpException(401) }, put = { _, _, _ -> })
        assertEquals(59, TankProgress.pendingPage0(ctx, "TANK_1"))
    }
}
