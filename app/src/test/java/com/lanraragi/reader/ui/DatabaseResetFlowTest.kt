package com.lanraragi.reader.ui

import android.app.Application
import android.content.DialogInterface
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DatabaseQuarantine
import com.lanraragi.reader.dao.DatabaseResetNotice
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * [DatabaseResetFlow], the "reset database" answer to a boot failure: only a
 * confirmed reset moves the database aside (kept for recovery, audit C04)
 * and restarts, and that reset is not announced again as damage (REL-02).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class DatabaseResetFlowTest {

    @get:Rule val appState = AppStateResetRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private val dbFile: File = context.getDatabasePath(AppDatabase.DB_NAME)
    private lateinit var controller: ActivityController<HostActivity>

    @Before
    fun setUp() {
        Settings.initialize(context)
        Settings.getPreferences().edit().remove(DatabaseResetNotice.KEY_SEEN_STAMP).commit()
        ShadowDialog.reset()
        restarts = 0
        io = StandardTestDispatcher()
        dbFile.parentFile!!.mkdirs()
        dbFile.parentFile!!.listFiles().orEmpty().forEach { it.delete() }
        dbFile.writeBytes(CONTENT)
        File(dbFile.path + "-wal").writeBytes(byteArrayOf(1))
        controller = Robolectric.buildActivity(HostActivity::class.java).setup()
    }

    @After
    fun tearDown() {
        controller.pause().stop().destroy()
        dbFile.parentFile!!.listFiles().orEmpty().forEach { it.delete() }
    }

    private fun answerConfirm(button: Int) {
        controller.get().flow.showConfirm()
        ShadowLooper.idleMainLooper()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(button).performClick()
        ShadowLooper.idleMainLooper()
    }

    /** The reset's file work, then what follows it on the main thread. */
    private fun runTheReset() {
        io.scheduler.advanceUntilIdle()
        ShadowLooper.idleMainLooper()
    }

    @Test
    fun `a confirmed reset moves the database aside, marks it as known and restarts`() {
        answerConfirm(DialogInterface.BUTTON_POSITIVE)
        assertEquals("no restart before the database is moved", 0, restarts)
        runTheReset()

        assertFalse("the next start must build an empty database", dbFile.exists())
        assertFalse(File(dbFile.path + "-wal").exists())
        val stamp = DatabaseQuarantine.newestStamp(dbFile)
        assertNotNull("the old database is kept for recovery", stamp)
        val kept = File(dbFile.parentFile, dbFile.name + DatabaseQuarantine.MARKER + stamp)
        assertArrayEquals(CONTENT, kept.readBytes())
        assertNull(
            "a reset the user chose is not reported as damage after the restart",
            DatabaseResetNotice.pendingStamp(dbFile, Settings.getPreferences()),
        )
        assertEquals(1, restarts)
    }

    @Test
    fun `a declined reset leaves the database alone and does not restart`() {
        answerConfirm(DialogInterface.BUTTON_NEGATIVE)
        runTheReset()

        assertArrayEquals(CONTENT, dbFile.readBytes())
        assertNull(DatabaseQuarantine.newestStamp(dbFile))
        assertEquals(0, restarts)
    }

    class HostActivity : AppCompatActivity() {
        lateinit var flow: DatabaseResetFlow

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.AppTheme)
            super.onCreate(savedInstanceState)
            flow = DatabaseResetFlow(this, restart = { restarts++ }, ioDispatcher = io)
        }
    }

    private companion object {
        val CONTENT = byteArrayOf(5, 4, 3, 2, 1)
        var restarts = 0
        var io = StandardTestDispatcher()
    }
}
