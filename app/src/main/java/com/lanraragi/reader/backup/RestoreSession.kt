package com.lanraragi.reader.backup

import android.util.Log
import com.lanraragi.reader.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** Where a restore stands; the settings screen draws its dialog from it. */
internal sealed interface RestoreState {
    data object Idle : RestoreState
    data object Reading : RestoreState
    data class Confirm(val backup: LrrBackup) : RestoreState
    data object Running : RestoreState
    data class Done(val result: BackupImporter.Result) : RestoreState
}

/**
 * One restore, from reading the picked file to the restart, kept outside the
 * settings screen (audit 2026-10-06 REL-05 follow-up). The screen that started
 * it can be recreated (rotation, theme or language switch) or left at any
 * step, so each [BackupController] only draws [state] while it is STARTED:
 * - a recreated screen picks up the confirmation, progress or summary where
 *   the old one was;
 * - a restore that finishes while the screen is in the background waits for
 *   it, and its restart runs from the user's tap in the foreground;
 * - with no screen left at all (the user backed out of settings), a finished
 *   restore restarts the app at once when it is in the foreground, and ends
 *   the process when it is in the background: starting an activity from the
 *   background is blocked or would pull the app to the front, and the next
 *   launch starts fresh anyway. Either way nothing keeps running on the
 *   in-memory copies the restore replaced.
 *
 * Every method runs on the main thread; [scope] must dispatch there.
 */
internal class RestoreSession(
    private val scope: CoroutineScope,
    private val io: CoroutineDispatcher,
    private val restoreBackup: suspend (LrrBackup) -> BackupImporter.Result,
    private val isAppInForeground: () -> Boolean,
    private val restartApp: () -> Unit,
    private val endProcess: () -> Unit,
    private val notify: (messageId: Int) -> Unit,
    private val recordFailure: (Throwable) -> Unit,
) {
    private val _state = MutableStateFlow<RestoreState>(RestoreState.Idle)
    val state: StateFlow<RestoreState> = _state.asStateFlow()

    private var screens = 0

    /** The last screen went away for a configuration change; its successor is on the way. */
    private var recreating = false

    /** No settings screen exists or is being recreated to draw [state]. */
    private val noScreen: Boolean get() = screens == 0 && !recreating

    /** A settings screen that can draw [state] was created. */
    fun screenCreated() {
        screens++
        recreating = false
    }

    /**
     * A settings screen was destroyed. A configuration change creates the next
     * one right after, so only a real exit counts as the screen being gone.
     */
    fun screenDestroyed(changingConfigurations: Boolean) {
        screens--
        if (changingConfigurations) recreating = screens == 0
        if (!noScreen) return
        when (val current = _state.value) {
            is RestoreState.Confirm -> _state.value = RestoreState.Idle
            is RestoreState.Done -> finishWithoutScreen(current)
            RestoreState.Idle, RestoreState.Reading, RestoreState.Running -> Unit
        }
    }

    /**
     * Reads the picked file with [load] (on [io]; null when it is not a valid
     * backup); a valid backup waits for the user's confirmation. A [load] that
     * throws means the file could not be read at all: the document provider
     * fails with more than an IOException (a revoked grant is a
     * SecurityException), and a 128 MiB backup can run out of memory. Whatever
     * it was, [state] leaves Reading, which otherwise refuses every later
     * restore until the process ends.
     */
    fun read(load: () -> LrrBackup?) {
        if (_state.value != RestoreState.Idle) return
        _state.value = RestoreState.Reading
        scope.launch {
            val backup = try {
                withContext(io) { load() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: IOException) {
                // An offline provider is an everyday failure: told to the user, not reported.
                unreadable(e)
                return@launch
            } catch (failure: Throwable) {
                unreadable(failure)
                recordOrRethrow(failure)
                return@launch
            }
            when {
                backup == null -> {
                    _state.value = RestoreState.Idle
                    notify(R.string.restore_invalid)
                }
                // The user left settings while the file was read: nobody asked any more.
                noScreen -> _state.value = RestoreState.Idle
                else -> _state.value = RestoreState.Confirm(backup)
            }
        }
    }

    private fun unreadable(failure: Throwable) {
        _state.value = RestoreState.Idle
        notify(R.string.restore_unreadable)
        Log.e(TAG, "Backup file unreadable", failure)
    }

    /** The user declined the confirmation. */
    fun cancel() {
        if (_state.value is RestoreState.Confirm) _state.value = RestoreState.Idle
    }

    /**
     * The user confirmed; runs the restore on [io], beyond any screen's
     * lifetime. This is the one place a failed restore ends:
     * - [restoreBackup] threw before its database transaction committed:
     *   nothing was changed, and the user is told so;
     * - it threw a [BackupImporter.CommittedRestoreException]: the rows are on
     *   the device, so it ends like a restore, with the summary and the
     *   restart that drops the in-memory copies of the replaced data.
     * Running shows a dialog the user cannot dismiss, so no failure, an Error
     * included, may leave [state] there.
     */
    fun confirm() {
        val confirm = _state.value as? RestoreState.Confirm ?: return
        _state.value = RestoreState.Running
        scope.launch {
            val result = try {
                withContext(io) { restoreBackup(confirm.backup) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: BackupImporter.CommittedRestoreException) {
                Log.e(TAG, "Restore failed after its database commit", e)
                recordFailure(e)
                e.result
            } catch (failure: Throwable) {
                _state.value = RestoreState.Idle
                notify(R.string.restore_failed)
                Log.e(TAG, "Restore failed", failure)
                recordOrRethrow(failure)
                return@launch
            }
            val done = RestoreState.Done(result)
            _state.value = done
            if (noScreen) finishWithoutScreen(done)
        }
    }

    /** An Error goes on to the scope's handler, which records it; an exception is recorded here. */
    private fun recordOrRethrow(failure: Throwable) {
        if (failure is Error) throw failure
        recordFailure(failure)
    }

    /** The user read the summary; restart so nothing keeps the replaced data. */
    fun acknowledge() {
        if (_state.value !is RestoreState.Done) return
        _state.value = RestoreState.Idle
        restartApp()
    }

    private fun finishWithoutScreen(done: RestoreState.Done) {
        if (_state.value != done) return
        _state.value = RestoreState.Idle
        if (isAppInForeground()) {
            notify(R.string.restore_done_restart)
            restartApp()
        } else {
            endProcess()
        }
    }

    private companion object {
        private const val TAG = "RestoreSession"
    }
}
