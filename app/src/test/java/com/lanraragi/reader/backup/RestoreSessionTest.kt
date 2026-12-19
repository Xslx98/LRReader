package com.lanraragi.reader.backup

import com.lanraragi.reader.R
import kotlinx.coroutines.CoroutineScope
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

    private var restoreResult: BackupImporter.Result? = result
    private var restoreError: Exception? = null
    private var foreground = true
    private var restarts = 0
    private var processEnds = 0
    private val messages = mutableListOf<Int>()

    private val session = RestoreSession(
        scope = CoroutineScope(dispatcher),
        io = dispatcher,
        restoreBackup = { restoreError?.let { throw it } ?: restoreResult },
        isAppInForeground = { foreground },
        restartApp = { restarts++ },
        endProcess = { processEnds++ },
        notify = { messages += it },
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

    @Test
    fun aFailedRestore_reportsAndChangesNothing() {
        restoreResult = null
        session.screenCreated()
        readAndConfirm()
        run()

        assertEquals(RestoreState.Idle, session.state.value)
        assertEquals(listOf(R.string.restore_failed), messages)
        assertEquals(0, restarts + processEnds)
    }

    /**
     * The progress dialog cannot be dismissed, so a restore that throws must
     * not leave the session in Running.
     */
    @Test
    fun aRestoreThatThrows_isReportedAsFailed_andTheNextRestoreStillWorks() {
        restoreError = IllegalStateException("database closed")
        session.screenCreated()
        readAndConfirm()
        run()

        assertEquals(RestoreState.Idle, session.state.value)
        assertEquals(listOf(R.string.restore_failed), messages)
        assertEquals(0, restarts + processEnds)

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
        session.read { throw SecurityException("grant revoked") }
        run()

        assertEquals(RestoreState.Idle, session.state.value)
        assertEquals(listOf(R.string.restore_invalid), messages)

        session.read { backup }
        run()
        assertEquals(RestoreState.Confirm(backup), session.state.value)
    }
}
