package com.lanraragi.reader.ui

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.launch

/**
 * One save at a time for a screen: starts a write that runs elsewhere (a
 * domain service), waits for it on [scope] (the screen's main-thread scope)
 * and hands its result back there. A request made while one runs is ignored,
 * so a second tap cannot save twice. Call it on the main thread.
 */
internal class SingleSave(
    private val scope: CoroutineScope,
    /** Told true when a save starts and false before its result is handed back. */
    private val onBusyChanged: (Boolean) -> Unit = {},
) {
    var busy: Boolean = false
        private set

    /** Starts the write with [start], then calls [then] with its result; false when one already runs. */
    fun <T> run(start: () -> Deferred<T>, then: (T) -> Unit): Boolean {
        if (busy) return false
        setBusy(true)
        val pending = try {
            start()
        } catch (e: Exception) {
            setBusy(false)
            throw e
        }
        scope.launch {
            val result = try {
                pending.await()
            } finally {
                setBusy(false)
            }
            then(result)
        }
        return true
    }

    private fun setBusy(value: Boolean) {
        busy = value
        onBusyChanged(value)
    }
}
