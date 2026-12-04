package com.lanraragi.reader.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The set-pattern screen saves once per tap and reacts only when the save answers. */
@OptIn(ExperimentalCoroutinesApi::class)
class SingleSaveTest {

    @Test
    fun the_result_is_handed_back_only_when_the_write_answers() = runTest(UnconfinedTestDispatcher()) {
        val busyChanges = mutableListOf<Boolean>()
        val save = SingleSave(this, onBusyChanged = { busyChanges += it })
        val write = CompletableDeferred<String>()
        val results = mutableListOf<String>()

        assertTrue(save.run(start = { write }, then = { results += it }))
        assertTrue(save.busy)
        assertEquals(emptyList<String>(), results)

        write.complete("saved")
        assertEquals(listOf("saved"), results)
        assertEquals(listOf(true, false), busyChanges)
    }

    @Test
    fun a_second_request_while_one_runs_starts_nothing() = runTest(UnconfinedTestDispatcher()) {
        val save = SingleSave(this)
        val first = CompletableDeferred<String>()
        var secondStarted = false
        save.run(start = { first }, then = {})

        assertFalse(save.run(start = { secondStarted = true; CompletableDeferred("x") }, then = {}))
        assertFalse(secondStarted)
        first.complete("done")
    }

    @Test
    fun busy_is_cleared_before_the_result_so_a_follow_up_can_save() = runTest(UnconfinedTestDispatcher()) {
        val save = SingleSave(this)
        var followUpAccepted = false
        save.run(start = { CompletableDeferred("first") }, then = {
            followUpAccepted = save.run(start = { CompletableDeferred("second") }, then = {})
        })
        assertTrue(followUpAccepted)
        assertFalse(save.busy)
    }

    @Test
    fun a_start_that_throws_leaves_the_screen_usable() = runTest(UnconfinedTestDispatcher()) {
        val save = SingleSave(this)
        try {
            save.run<String>(start = { throw IllegalStateException("boom") }, then = {})
        } catch (_: IllegalStateException) {
        }
        assertFalse(save.busy)
    }
}
