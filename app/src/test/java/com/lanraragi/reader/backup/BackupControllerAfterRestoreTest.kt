package com.lanraragi.reader.backup

import com.lanraragi.reader.backup.BackupController.AfterRestore
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Audit 2026-10-06 REL-05: a restore that finished after the settings screen
 * was recreated (rotation) never restarted the app, so the download manager
 * and caches kept their pre-restore copies.
 */
class BackupControllerAfterRestoreTest {

    @Test
    fun aRestoreThatOutlivedItsScreen_restartsRightAway() {
        assertEquals(AfterRestore.RESTART_NOW, BackupController.afterRestore(restored = true, screenAttached = false))
    }

    @Test
    fun aRestoreWithItsScreen_showsTheSummaryFirst() {
        assertEquals(AfterRestore.SHOW_SUMMARY, BackupController.afterRestore(restored = true, screenAttached = true))
    }

    @Test
    fun aFailedRestore_changedNothing_andOnlyReports() {
        assertEquals(AfterRestore.REPORT_FAILURE, BackupController.afterRestore(restored = false, screenAttached = false))
        assertEquals(AfterRestore.REPORT_FAILURE, BackupController.afterRestore(restored = false, screenAttached = true))
    }
}
