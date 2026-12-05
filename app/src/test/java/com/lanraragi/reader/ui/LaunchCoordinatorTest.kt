package com.lanraragi.reader.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [LaunchCoordinator]: the launch route without waiting on the main thread (plan 2026-12-04 F6). */
class LaunchCoordinatorTest {

    private val scheduler = TestCoroutineScheduler()
    private val scope = CoroutineScope(StandardTestDispatcher(scheduler))
    private val ready = ArrayList<LaunchState>()
    private val configured = LaunchState(locked = false, configured = true)

    private fun coordinator(
        now: () -> LaunchState?,
        await: suspend () -> LaunchState = { error("not expected to wait") },
        scope: CoroutineScope = this.scope,
    ) = LaunchCoordinator(scope, now, await, onReady = { ready += it })

    @Test
    fun `a known state routes at once and never waits`() {
        val launch = coordinator(now = { configured })

        launch.begin()
        scheduler.advanceUntilIdle()

        assertFalse(launch.isPending)
        assertEquals(configured, launch.state)
        assertEquals(emptyList<LaunchState>(), ready)
    }

    @Test
    fun `profiles that load after 2_5 s still route a configured user to the list, not onboarding`() {
        val launch = coordinator(now = { null }, await = {
            delay(2_500)
            configured
        })

        launch.begin()
        assertTrue(launch.isPending)
        assertNull("requests queue while the route is decided", launch.stateOrDefer())
        scheduler.advanceTimeBy(2_000)
        assertEquals("the old main-thread bound (2 s) is not a deadline any more", emptyList<LaunchState>(), ready)
        scheduler.advanceUntilIdle()

        assertEquals(listOf(configured), ready)
        assertFalse(launch.isPending)
        assertEquals(configured, launch.stateOrDefer())
    }

    @Test
    fun `a stage recreated during the wait launches exactly once`() {
        val firstScope = CoroutineScope(StandardTestDispatcher(scheduler))
        val gate = CompletableDeferred<LaunchState>()
        coordinator(now = { null }, await = { gate.await() }, scope = firstScope).begin()
        scheduler.advanceUntilIdle()

        // Rotation: the old activity's lifecycle scope dies with it; the new
        // stage restores with its launch still pending.
        firstScope.cancel()
        val second = coordinator(now = { configured }, await = { gate.await() })
        second.begin(restoredPending = true)
        gate.complete(configured)
        scheduler.advanceUntilIdle()

        assertEquals(listOf(configured), ready)
    }

    @Test
    fun `a request on a stage with no route yet starts the wait once`() {
        var waits = 0
        val launch = coordinator(now = { null }, await = {
            waits++
            configured
        })

        assertNull(launch.stateOrDefer())
        assertNull(launch.stateOrDefer())
        scheduler.advanceUntilIdle()

        assertEquals(1, waits)
        assertEquals(listOf(configured), ready)
    }
}
