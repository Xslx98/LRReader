package com.lanraragi.reader.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import android.net.wifi.WifiManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowPowerManager
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Unit tests for [DownloadKeepAlive] — the CPU/Wi-Fi keep-alive that stops
 * active downloads from stalling when the screen turns off.
 *
 * Regression guard for: "downloads pause when I lock the screen / leave the
 * app". The foreground service keeps the process alive but cannot keep the CPU
 * awake; this helper is what does, so verify it actually grabs and frees the
 * lock on demand.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class DownloadKeepAliveTest {

    private lateinit var context: Context
    private lateinit var keepAlive: DownloadKeepAlive

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        keepAlive = DownloadKeepAlive(context)
    }

    @Test
    fun startsUnheld() {
        assertFalse("a fresh keep-alive must not hold any lock", keepAlive.isHeld)
    }

    /** The CPU lock this keep-alive created (it is the only one made in this test). */
    private fun cpuLockHeld() = ShadowPowerManager.getLatestWakeLock().isHeld

    private fun wifiLocksHeld() =
        shadowOf(context.getSystemService(Context.WIFI_SERVICE) as WifiManager).activeLockCount

    @Test
    fun acquire_holdsTheCpuLockAndTheWifiLock() {
        keepAlive.acquire()

        // Each on its own: isHeld alone is true with either one.
        assertTrue("the CPU must stay awake", cpuLockHeld())
        assertEquals("the Wi-Fi radio must stay up", 1, wifiLocksHeld())
        assertTrue(keepAlive.isHeld)
    }

    @Test
    fun release_freesBothLocks() {
        keepAlive.acquire()
        keepAlive.release()

        assertFalse("the CPU lock must go when downloads go idle", cpuLockHeld())
        assertEquals("so must the Wi-Fi lock", 0, wifiLocksHeld())
        assertFalse(keepAlive.isHeld)
    }

    @Test
    fun acquire_isIdempotent() {
        keepAlive.acquire()
        keepAlive.acquire()
        // Non-reference-counted: a single release must fully clear, even after
        // two acquires (a second START intent on an already-running service).
        keepAlive.release()
        assertFalse("non-reference-counted lock must clear with one release", cpuLockHeld())
        assertEquals(0, wifiLocksHeld())
    }

    @Test
    fun release_withoutAcquire_isSafe() {
        keepAlive.release()
        assertFalse(keepAlive.isHeld)
    }

    @Test
    fun shouldHold_onlyWhileSomeActiveDownloadIsNotWaitingForTheNetwork() {
        assertTrue("between downloads", DownloadKeepAlive.shouldHold(emptyList(), emptySet()))
        assertTrue(DownloadKeepAlive.shouldHold(listOf("a", "b"), setOf("a")))
        assertFalse(DownloadKeepAlive.shouldHold(listOf("a", "b"), setOf("a", "b")))
        assertTrue(
            "a stale waiting entry of a download no longer active does not count",
            DownloadKeepAlive.shouldHold(listOf("b"), setOf("a")),
        )
    }
}
