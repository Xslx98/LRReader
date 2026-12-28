package com.lanraragi.reader.reading

import org.junit.Assert.*
import org.junit.Test

class DirectionProbePolicyTest {
    private var now = 0L
    private val policy = DirectionProbePolicy { now }
    private val home = ProbeServer(1, 3)
    private val other = ProbeServer(2, 3)

    @Test
    fun timeoutsMustBeConsecutiveAndIsolatedByServer() {
        repeat(2) { policy.record(home, 408) }
        policy.record(home, 206)
        repeat(2) { policy.record(home, 408) }
        assertTrue(policy.allowed(home))
        policy.record(home, 408)
        assertFalse(policy.allowed(home))
        assertTrue(policy.allowed(other))
        now += 599_999
        assertFalse(policy.allowed(home))
        now++
        assertTrue(policy.allowed(home))
    }

    @Test
    fun authFailureRequiresNewCredentialsAndIgnoredRangesBackOff() {
        policy.record(home, 401)
        now += 86400_000
        assertFalse(policy.allowed(home))
        val updated = home.copy(credentials = 4)
        assertTrue(policy.allowed(updated))
        policy.record(updated, 200)
        assertTrue(policy.allowed(updated))
        policy.record(updated, 200)
        assertFalse(policy.allowed(updated))
        now += 600_000
        assertTrue(policy.allowed(updated))
        policy.record(updated, 429)
        assertFalse(policy.allowed(updated))
    }

    @Test
    fun automaticRequestsNeedPositivePermissionAndSpareCapacity() {
        val ready = ProbeAccess(foreground = true, powerSave = false, busy = false, unmetered = true)
        assertTrue(ready.permits(0))
        assertFalse(ready.copy(unmetered = false).permits(0))
        assertTrue(ready.copy(unmetered = false).permits(1))
        assertFalse(ready.copy(foreground = false).permits(1))
        assertFalse(ready.copy(powerSave = true).permits(1))
        assertFalse(ready.copy(busy = true).permits(1))
        assertFalse(ready.permits(2))
        assertFalse(ready.permits(-1))
    }
}
