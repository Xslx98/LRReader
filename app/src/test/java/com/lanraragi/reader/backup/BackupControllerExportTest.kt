package com.lanraragi.reader.backup

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.BuildConfig
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.module.CoroutineModule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.function.Supplier

/**
 * Settings, Advanced, "Back up": [BackupController] writes the backup to the
 * document the user picked and says how it went. A document that cannot be
 * written used to end the job without a word when the failure was not an
 * IOException (a revoked grant is a SecurityException).
 *
 * The test goes the user's way: the screen starts the backup, the system
 * document picker answers with a Uri.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class BackupControllerExportTest {

    class Screen : Fragment() {
        lateinit var backup: BackupController

        override fun onCreate(savedInstanceState: Bundle?) {
            super.onCreate(savedInstanceState)
            backup = BackupController(this)
        }
    }

    @get:Rule
    val appState = AppStateResetRule()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val uncaught = CopyOnWriteArrayList<Throwable>()
    private val document = Uri.parse("content://documents.test/backup.json")
    private lateinit var host: ActivityController<FragmentActivity>
    private lateinit var activity: FragmentActivity
    private lateinit var screen: Screen

    @Before
    fun setUp() {
        Settings.initialize(context)
        ServiceRegistry.initializeForTest(CoroutineModule(nonFatalSink = { uncaught += it }))
        host = Robolectric.buildActivity(FragmentActivity::class.java).setup()
        activity = host.get()
        screen = Screen()
        activity.supportFragmentManager.beginTransaction().add(screen, "screen").commitNow()
    }

    @After
    fun tearDown() {
        host.pause().stop().destroy()
        assertEquals("the export left an uncaught failure", emptyList<Throwable>(), uncaught.toList())
    }

    /** The user taps "Back up" and picks [document] in the system picker. */
    private fun backUpToTheDocument() {
        screen.backup.startBackup()
        val picker = shadowOf(activity).nextStartedActivityForResult
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, picker.intent.action)
        shadowOf(activity).receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(document))
    }

    private fun awaitToast(): String {
        awaitUntil(message = "the export never told the user how it went; uncaught: $uncaught") {
            ShadowToast.getLatestToast() != null
        }
        return ShadowToast.getTextOfLatestToast()
    }

    @Test
    fun theBackup_isWrittenToThePickedDocument_andReported() {
        val written = ByteArrayOutputStream()
        shadowOf(context.contentResolver).registerOutputStream(document, written)

        backUpToTheDocument()

        assertEquals(context.getString(R.string.backup_done), awaitToast())
        val backup = BackupCodec.read(ByteArrayInputStream(written.toByteArray()))
        assertEquals(BuildConfig.VERSION_NAME, backup.appVersion)
    }

    @Test
    fun overlappingBackupDoesNotOpenAnotherDocument() {
        val opened = CountDownLatch(1)
        val release = CountDownLatch(1)
        val closed = CountDownLatch(1)
        shadowOf(context.contentResolver).registerOutputStreamSupplier(
            document,
            Supplier {
                opened.countDown()
                check(release.await(10, TimeUnit.SECONDS))
                object : ByteArrayOutputStream() {
                    override fun close() = closed.countDown()
                }
            },
        )
        try {
            backUpToTheDocument()
            check(opened.await(5, TimeUnit.SECONDS))
            backUpToTheDocument()
            assertEquals(context.getString(R.string.backup_busy), awaitToast())
        } finally {
            release.countDown()
        }
        check(closed.await(5, TimeUnit.SECONDS))
        awaitUntil(message = "first export never completed") {
            ShadowToast.getTextOfLatestToast() == context.getString(R.string.backup_done)
        }
    }

    @Test
    fun aFullDestinationIsReportedAsOutOfSpace() {
        shadowOf(context.contentResolver).registerOutputStreamSupplier(
            document,
            Supplier { throw java.io.IOException("full", android.system.ErrnoException("write", android.system.OsConstants.ENOSPC)) },
        )
        backUpToTheDocument()
        assertEquals(context.getString(R.string.download_failure_no_space), awaitToast())
    }

    @Test
    fun aDocumentWhoseGrantWasRevoked_isReportedAsAFailedBackup() {
        shadowOf(context.contentResolver).registerOutputStreamSupplier(
            document,
            Supplier { throw SecurityException("grant revoked") },
        )

        backUpToTheDocument()

        assertEquals(context.getString(R.string.backup_failed), awaitToast())
    }
}
