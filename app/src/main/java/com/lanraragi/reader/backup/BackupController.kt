package com.lanraragi.reader.backup

import android.content.Context
import android.net.Uri
import android.os.Process
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.lanraragi.reader.LRReaderApplication
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.diagnostics.Analytics
import com.lanraragi.reader.diagnostics.Crash
import com.lanraragi.reader.reading.GalleryProvider2
import com.lanraragi.reader.settings.DownloadSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Settings → Advanced → back up / restore (audit C05, ruling R18). Files go
 * through the system document picker; nothing is written without the user
 * choosing a place. The restore itself lives in a process-wide
 * [RestoreSession], so a recreated or abandoned screen cannot lose it; this
 * controller only draws the session's dialog while its fragment is STARTED.
 * The app restarts afterwards because the download manager and caches hold
 * in-memory copies of what changed.
 *
 * Construct during the fragment's onCreate (it registers activity-result launchers).
 */
class BackupController(private val fragment: Fragment) {

    private val app: Context = fragment.requireContext().applicationContext
    private val session = restoreSession(app)
    private var dialog: AlertDialog? = null
    private var dialogState: RestoreState? = null

    private val createDocument = fragment.registerForActivityResult(
        ActivityResultContracts.CreateDocument(MIME_JSON)
    ) { uri -> if (uri != null) export(uri) }

    private val openDocument = fragment.registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> if (uri != null) session.read { readBackupFile(app, uri) } }

    init {
        session.screenCreated()
        fragment.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                session.screenDestroyed(changingConfigurations = fragment.activity?.isChangingConfigurations == true)
            }
        })
        fragment.lifecycleScope.launch {
            fragment.repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    session.state.collect(::render)
                } finally {
                    // Shown again by the next start (or the recreated screen).
                    dismissDialog()
                }
            }
        }
    }

    fun startBackup() {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.US).format(Date())
        createDocument.launch("LRReader-backup-$stamp.json")
    }

    fun startRestore() {
        openDocument.launch(arrayOf(MIME_JSON, "application/octet-stream", "text/plain"))
    }

    private fun export(uri: Uri) {
        ServiceRegistry.coroutineModule.ioScope.launch {
            if (!exporting.compareAndSet(false, true)) {
                withContext(Dispatchers.Main) {
                    Toast.makeText(app, R.string.backup_busy, Toast.LENGTH_LONG).show()
                }
                return@launch
            }
            val message = try {
                BackupCodec.export(exporter(app).collect(), app.cacheDir) {
                    app.contentResolver.openOutputStream(uri, "wt") ?: throw IOException("No output stream")
                }
                R.string.backup_done
            } catch (e: CancellationException) {
                throw e
            } catch (_: BackupFormatException) {
                R.string.backup_too_large
            } catch (e: IOException) {
                Log.e(TAG, "Backup export failed", e)
                val errno = (e.cause as? android.system.ErrnoException)?.errno
                if (errno == android.system.OsConstants.ENOSPC) R.string.download_failure_no_space else R.string.backup_failed
            } catch (e: Exception) {
                // A revoked grant is a SecurityException and the snapshot can fail in
                // SQLite: either used to end the job without telling the user.
                Log.e(TAG, "Backup export failed", e)
                recordFailure(e)
                R.string.backup_failed
            } finally {
                exporting.set(false)
            }
            withContext(Dispatchers.Main) {
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun render(state: RestoreState) {
        if (state == dialogState && dialog?.isShowing == true) return
        dismissDialog()
        val context = fragment.context ?: return
        dialogState = state
        dialog = when (state) {
            is RestoreState.Confirm -> confirmDialog(context, state.backup)
            RestoreState.Running -> AlertDialog.Builder(context)
                .setMessage(R.string.restore_running)
                .setCancelable(false)
                .show()
            is RestoreState.Done -> summaryDialog(context, state.result)
            RestoreState.Idle, RestoreState.Reading -> null
        }
    }

    private fun dismissDialog() {
        dialog?.dismiss()
        dialog = null
        dialogState = null
    }

    private fun confirmDialog(context: Context, backup: LrrBackup): AlertDialog {
        val created = DateFormat.getDateTimeInstance().format(Date(backup.createdAt * MILLIS))
        return AlertDialog.Builder(context)
            .setTitle(R.string.restore_confirm_title)
            .setMessage(
                context.getString(R.string.restore_confirm_message, created, backup.profiles.size, backup.archives.size)
            )
            .setNegativeButton(android.R.string.cancel) { _, _ -> session.cancel() }
            .setPositiveButton(R.string.restore_action) { _, _ -> session.confirm() }
            .setOnCancelListener { session.cancel() }
            .show()
    }

    private fun summaryDialog(context: Context, result: BackupImporter.Result): AlertDialog {
        val counts = context.getString(
            R.string.restore_done_message,
            result.archivesRestored, result.downloadsRelinked, result.downloadsSkipped, result.profilesAdded,
        )
        val keys = if (result.profilesAdded > 0) context.getString(R.string.restore_done_keys) else null
        val message = listOfNotNull(counts, keys, context.getString(R.string.restore_done_restart))
            .joinToString("\n\n")
        return AlertDialog.Builder(context)
            .setTitle(R.string.restore_done_title)
            .setMessage(message)
            .setCancelable(false)
            .setPositiveButton(android.R.string.ok) { _, _ -> session.acknowledge() }
            .show()
    }

    private companion object {
        private const val TAG = "BackupController"
        private const val MIME_JSON = "application/json"
        private const val MILLIS = 1000L
        private val exporting = AtomicBoolean()

        /** One per process; touched on the main thread only. */
        private var shared: RestoreSession? = null

        fun restoreSession(app: Context): RestoreSession = shared ?: RestoreSession(
            scope = ServiceRegistry.coroutineModule.applicationScope,
            io = ServiceRegistry.coroutineModule.ioDispatcher,
            // Failures are the session's: it knows what to tell the user and whether to restart.
            restoreBackup = { backup -> importer(app).restore(backup) },
            isAppInForeground = {
                ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            },
            restartApp = { (app as? LRReaderApplication)?.restart() },
            endProcess = { Process.killProcess(Process.myPid()) },
            notify = { messageId -> Toast.makeText(app, messageId, Toast.LENGTH_LONG).show() },
            recordFailure = ::recordFailure,
        ).also { shared = it }

        /** A failure nobody expected: kept like one the coroutine scope's handler caught. */
        private fun recordFailure(failure: Throwable) {
            Analytics.recordException(failure)
            Crash.saveNonFatal(failure)
        }

        /**
         * @return null for a file that was read and is not a backup this version
         *   takes; a file that could not be read at all throws, and the session
         *   tells the two apart for the user
         */
        private fun readBackupFile(app: Context, uri: Uri): LrrBackup? = try {
            val input = app.contentResolver.openInputStream(uri) ?: throw IOException("No input stream")
            input.use { BackupCodec.read(it) }
        } catch (e: BackupFormatException) {
            Log.e(TAG, "Not a backup file", e)
            null
        }

        private fun exporter(app: Context) = BackupExporter(
            AppDatabase.getInstance(app), Settings.getPreferences(), readingProgress(app),
        )

        private fun importer(app: Context) = BackupImporter(
            AppDatabase.getInstance(app), Settings.getPreferences(), readingProgress(app),
            DownloadRelinker.onDisk(), DownloadSettings::getCurrentDownloadRootUri,
        )

        private fun readingProgress(app: Context) =
            app.getSharedPreferences(GalleryProvider2.SP_READING_PROGRESS, Context.MODE_PRIVATE)
    }
}
