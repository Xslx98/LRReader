package com.lanraragi.reader.backup

import com.lanraragi.reader.R
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Audit 2026-10-06 REL-05 follow-up: a restore must survive its settings
 * screen being recreated or left at any step, and must never relaunch the app
 * from the background.
 */
class RestoreSessionTest {

    private val scheduler = TestCoroutineScheduler()
    private val dispatcher = StandardTestDispatcher(scheduler)
    private val backup = LrrBackup(createdAt = 1)
    private val result = BackupImporter.Result(archivesRestored = 3)

    private var restoreError: Throwable? = null
    private var foreground = true
    private var restarts = 0
    private var processEnds = 0
    private val messages = mutableListOf<Int>()

    /**
     * What the session kept a record of itself, and what it left to the scope's
     * handler. Compared as text: coroutines may hand over a copy of a failure.
     */
    private val recorded = mutableListOf<Throwable>()
    private val uncaught = mutableListOf<Throwable>()

    private val session = RestoreSession(
        // Like the application scope: one failed job does not end the scope.
        scope = CoroutineScope(SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, e -> uncaught += e }),
        io = dispatcher,
        restoreBackup = { restoreError?.let { throw it } ?: result },
        isAppInForeground = { foreground },
        restartApp = { restarts++ },
        endProcess = { processEnds++ },
        notify = { messages += it },
        recordFailure = { recorded += it },
    )

    private fun run() = scheduler.advanceUntilIdle()

    private fun readAndConfirm() {
        session.read { backup }
        run()
        session.confirm()
    }

    @Test
    fun aRecreatedScreen_findsTheConfirmationTheOldOneWasAskingFor() {
        session.screenCreated()
        session.read { backup }
        session.screenDestroyed(changingConfigurations = true)
        session.screenCreated()
        run()

        assertEquals(RestoreState.Confirm(backup), session.state.value)
    }

    @Test
    fun aRestoreFinishedDuringARotation_waitsForTheNewScreen_andRestartsOnItsTap() {
        session.screenCreated()
        readAndConfirm()
        session.screenDestroyed(changingConfigurations = true)
        run()
        session.screenCreated()

        assertEquals(RestoreState.Done(result), session.state.value)
        assertEquals(0, restarts)
        session.acknowledge()
        assertEquals(1, restarts)
        assertEquals(RestoreState.Idle, session.state.value)
    }

    @Test
    fun aRestoreFinishedWhileTheScreenIsInTheBackground_waitsForTheUser() {
        session.screenCreated()
        readAndConfirm()
        foreground = false
        run()

        assertEquals(RestoreState.Done(result), session.state.value)
        assertEquals(0, restarts)
        assertEquals(0, processEnds)
    }

    @Test
    fun noScreenLeft_inTheForeground_restartsRightAway() {
        session.screenCreated()
        readAndConfirm()
        session.screenDestroyed(changingConfigurations = false)
        run()

        assertEquals(1, restarts)
        assertEquals(listOf(R.string.restore_done_restart), messages)
        assertEquals(RestoreState.Idle, session.state.value)
    }

    @Test
    fun noScreenLeft_inTheBackground_endsTheProcessInsteadOfLaunchingAnActivity() {
        session.screenCreated()
        readAndConfirm()
        session.screenDestroyed(changingConfigurations = false)
        foreground = false
        run()

        assertEquals(0, restarts)
        assertEquals(1, processEnds)
    }

    @Test
    fun aSummaryWaitingForAScreenThatIsThenLeft_isFinishedWithoutIt() {
        session.screenCreated()
        readAndConfirm()
        run()
        foreground = false
        session.screenDestroyed(changingConfigurations = false)

        assertEquals(1, processEnds)
        assertEquals(RestoreState.Idle, session.state.value)
    }

    @Test
    fun leavingSettingsDropsAnUnansweredConfirmation_andAFileStillBeingRead() {
        session.screenCreated()
        session.read { backup }
        run()
        session.screenDestroyed(changingConfigurations = false)
        assertEquals(RestoreState.Idle, session.state.value)

        session.screenCreated()
        session.read { backup }
        session.screenDestroyed(changingConfigurations = false)
        run()
        assertEquals(RestoreState.Idle, session.state.value)
        assertEquals(0, restarts + processEnds)
    }

    /**
     * The progress dialog cannot be dismissed, so a restore that throws must
     * not leave the session in Running.
     */
    @Test
    fun aRestoreThatThrows_isReportedAsFailed_andTheNextRestoreStillWorks() {
        val failure = IllegalStateException("database closed")
        restoreError = failure
        session.screenCreated()
        readAndConfirm()
        run()

        assertEquals(RestoreState.Idle, session.state.value)
        assertEquals(listOf(R.string.restore_failed), messages)
        assertEquals(0, restarts + processEnds)
        assertEquals(listOf(failure.toString()), recorded.map { it.toString() })

        restoreError = null
        readAndConfirm()
        run()
        assertEquals(RestoreState.Done(result), session.state.value)
    }

    @Test
    fun anInvalidFile_isReported_andCancelReturnsToIdle() {
        session.screenCreated()
        session.read { null }
        run()
        assertEquals(listOf(R.string.restore_invalid), messages)

        session.read { backup }
        run()
        session.cancel()
        assertEquals(RestoreState.Idle, session.state.value)
    }

    /**
     * Audit 2026-12-18 D-G2: a picked file whose provider throws something
     * other than an IOException (a revoked document grant is a
     * SecurityException) used to leave the session in Reading for the rest of
     * the process, and every later restore was ignored.
     */
    @Test
    fun aFileThatCannotBeOpened_isReported_andTheNextRestoreStillWorks() {
        session.screenCreated()
        val failure = SecurityException("grant revoked")
        session.read { throw failure }
        run()

        assertEquals(RestoreState.Idle, session.state.value)
        // Not "this is not a backup": nobody could look inside the file.
        assertEquals(listOf(R.string.restore_unreadable), messages)
        assertEquals(listOf(failure.toString()), recorded.map { it.toString() })

        session.read { backup }
        run()
        assertEquals(RestoreState.Confirm(backup), session.state.value)
    }

    /** A provider that is offline is an everyday failure: told to the user, not filed as a defect. */
    @Test
    fun aFileWhoseProviderFails_isReportedAsUnreadable_withoutARecord() {
        session.screenCreated()
        session.read { throw java.io.IOException("provider offline") }
        run()

        assertEquals(RestoreState.Idle, session.state.value)
        assertEquals(listOf(R.string.restore_unreadable), messages)
        assertEquals(emptyList<Throwable>(), recorded)
    }

    /**
     * A backup may be 128 MiB of JSON: running out of memory while reading it
     * is an Error, not an Exception. The session still lets go of the file,
     * and the Error still reaches the scope's handler.
     */
    @Test
    fun aReadThatDiesWithAnError_freesTheSession_andLeavesTheErrorToTheScope() {
        val error = OutOfMemoryError("backup too large (test)")
        session.screenCreated()
        session.read { throw error }
        run()

        assertEquals(RestoreState.Idle, session.state.value)
        assertEquals(listOf(R.string.restore_unreadable), messages)
        assertEquals(listOf(error.toString()), uncaught.map { it.toString() })

        session.read { backup }
        run()
        assertEquals(RestoreState.Confirm(backup), session.state.value)
    }

    @Test
    fun aRestoreThatDiesWithAnError_closesTheProgressDialog_andLeavesTheErrorToTheScope() {
        val error = OutOfMemoryError("restore too large (test)")
        restoreError = error
        session.screenCreated()
        readAndConfirm()
        run()

        assertEquals(RestoreState.Idle, session.state.value)
        assertEquals(listOf(R.string.restore_failed), messages)
        assertEquals(listOf(error.toString()), uncaught.map { it.toString() })
        assertEquals(0, restarts + processEnds)
    }

    /**
     * The database part is committed and a later step threw: "nothing was
     * changed" would be untrue and the app would keep running on the old
     * in-memory copies. It ends like a restore, restart included.
     */
    @Test
    fun aRestoreThatFailsAfterItsCommit_stillEndsWithTheSummaryAndTheRestart() {
        val cause = IllegalStateException("settings file unwritable")
        restoreError = BackupImporter.CommittedRestoreException(result, cause)
        session.screenCreated()
        readAndConfirm()
        run()

        assertEquals(RestoreState.Done(result), session.state.value)
        assertEquals(emptyList<Int>(), messages)
        assertEquals(listOf(cause.toString()), recorded.map { it.cause.toString() })
        session.acknowledge()
        assertEquals(1, restarts)
    }
}
