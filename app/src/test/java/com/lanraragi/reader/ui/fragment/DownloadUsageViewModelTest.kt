package com.lanraragi.reader.ui.fragment

import com.lanraragi.reader.download.DownloadStorageUsage.Target
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class DownloadUsageViewModelTest {
    @Test
    fun rotationKeepsOneManualWalkAndCancelRestoresPreviousSummaryWithoutWalking() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            var calls = 0
            var cancelled = false
            val model = DownloadUsageViewModel(dispatcher) { _, force ->
                calls++
                if (force) try {
                    awaitCancellation()
                } finally {
                    cancelled = true
                }
                42L
            }
            val rows = listOf(Target("one", null, true))
            model.load(rows)
            testScheduler.runCurrent()
            model.load(rows, true)
            testScheduler.runCurrent()
            model.load(rows)
            testScheduler.runCurrent()
            assertFalse(cancelled)
            model.cancel()
            testScheduler.runCurrent()
            assertEquals(2, calls)
            assertEquals(true, cancelled)
            assertEquals(42L, model.state.value.usage?.bytes)
            assertFalse(model.state.value.refreshing)
        } finally {
            Dispatchers.resetMain()
        }
    }
}
