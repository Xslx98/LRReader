package com.lanraragi.reader.security

import android.os.SystemClock
import com.lanraragi.reader.AppStateResetRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

/**
 * The app-lock lockout on the production clock (no fake installed, unlike
 * [PatternLockoutTest]): it counts down on time since boot, sleep included.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class PatternLockoutClockTest {

    /** Installs an empty credential store, which also puts the production clock in place. */
    @get:Rule val appState = AppStateResetRule()

    @Test
    fun theLockoutRunsOutWhileTheDeviceSleepsAndOnNoOtherClock() {
        repeat(5) { AppLockCredentials.recordFailure() }
        assertEquals(30_000L, AppLockCredentials.getLockoutRemainingMs())

        // Deep sleep moves the time since boot only: uptime stands still and
        // ten seconds of wall-clock time do not pass in this test.
        val uptime = SystemClock.uptimeMillis()
        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(10))
        assertEquals("the sleep must not move uptime", uptime, SystemClock.uptimeMillis())

        assertEquals(20_000L, AppLockCredentials.getLockoutRemainingMs())

        ShadowSystemClock.simulateDeepSleep(Duration.ofSeconds(20))
        assertFalse(AppLockCredentials.isLockedOut())
    }
}
