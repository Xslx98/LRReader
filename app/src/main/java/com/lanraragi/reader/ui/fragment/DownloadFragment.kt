/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lanraragi.reader.ui.fragment

import android.app.Activity
import android.app.ProgressDialog
import android.content.Intent
import android.util.Log
import android.media.MediaScannerConnection
import android.net.Uri
import android.content.Context
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.format.Formatter
import android.view.View
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat

import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.download.DownloadLoadState
import com.lanraragi.reader.download.DownloadManager
import com.lanraragi.reader.download.DownloadStorageUsage
import com.lanraragi.reader.download.InvalidDownloadCleaner
import com.lanraragi.reader.settings.DownloadSettings
import com.lanraragi.reader.backup.readDownloadCsv
import com.lanraragi.reader.backup.toCSV
import com.lanraragi.reader.storage.StorageFile
import com.lanraragi.framework.util.ExceptionUtils
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.lanraragi.reader.storage.NoMediaFiles

class DownloadFragment : PreferenceFragmentCompat(),
    Preference.OnPreferenceChangeListener,
    Preference.OnPreferenceClickListener {

    private var mDownloadLocation: Preference? = null
    private var mStorageUsage: Preference? = null
    private var refreshingSize = false
    private var storageUsageJob: Job? = null

    private val importFileLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            executeImportDownload(result.data?.data)
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.download_settings)

        val mediaScan = findPreference<Preference>(DownloadSettings.KEY_MEDIA_SCAN)
        mDownloadLocation = findPreference(KEY_DOWNLOAD_LOCATION)
        mStorageUsage = findPreference(KEY_DOWNLOAD_STORAGE_USAGE)
        mStorageUsage?.isSelectable = false
        findPreference<Preference>("download_remeasure")?.setOnPreferenceClickListener {
            updateStorageUsage(!refreshingSize)
            true
        }
        val exportDownloadItems = findPreference<Preference>(KEY_EXPORT_DOWNLOAD_ITEMS)
        val importDownloadItems = findPreference<Preference>(KEY_IMPORT_DOWNLOAD_ITEMS)
        val cleanInvalidDownload = findPreference<Preference>(KEY_CLEAN_INVALID_DOWNLOAD)

        onUpdateDownloadLocation()

        mediaScan?.onPreferenceChangeListener = this

        // Downloads are written with java.io.File and must live in app file:// storage,
        // so the location is fixed (no SAF tree picker). Show it as a read-only summary.
        mDownloadLocation?.isSelectable = false
        exportDownloadItems?.onPreferenceClickListener = this
        importDownloadItems?.onPreferenceClickListener = this
        cleanInvalidDownload?.onPreferenceClickListener = this
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        findPreference<com.lanraragi.reader.preference.CleanRedundancyPreference>("clean_redundancy")?.owner =
            viewLifecycleOwner
        val manager = ServiceRegistry.dataModule.downloadManager
        // Measure once the download list has loaded, again when a download changes
        // state while the screen is open, and on every return (downloads may have
        // finished or been deleted while away). Finished downloads are cached, so a
        // repeat walks only unfinished ones.
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                DownloadStorageUsage.measureTriggers(manager.loadState, manager.observeDownloadStates())
                    .collect(::onDownloadsChanged)
            }
        }
    }

    private fun onDownloadsChanged(state: DownloadLoadState) {
        val pref = mStorageUsage ?: return
        when (state) {
            DownloadLoadState.Loading -> {
                storageUsageJob?.cancel()
                pref.setSummary(R.string.settings_download_storage_usage_calculating)
            }
            // A failed load must not look like "no downloads": show nothing.
            is DownloadLoadState.Failed -> {
                storageUsageJob?.cancel()
                pref.summary = null
            }
            DownloadLoadState.Loaded -> updateStorageUsage(refreshingSize)
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        mDownloadLocation = null
        mStorageUsage = null
    }

    private fun updateStorageUsage(refresh: Boolean = false) {
        val pref = mStorageUsage ?: return
        val manager = ServiceRegistry.dataModule.downloadManager
        // Before the load ends the list is empty; onDownloadsChanged measures then.
        if (manager.loadState.value != DownloadLoadState.Loaded) return
        // Snapshot on main (DownloadManager and its rows are main-thread confined), measure on IO.
        val targets = DownloadStorageUsage.snapshot(manager.downloadInfoList)
        setRefreshingSize(refresh && targets.isNotEmpty())
        if (targets.isEmpty()) {
            storageUsageJob?.cancel()
            pref.setSummary(R.string.settings_download_storage_usage_none)
            return
        }
        if (refresh || pref.summary == null) pref.setSummary(R.string.settings_download_storage_usage_calculating)
        storageUsageJob?.cancel()
        storageUsageJob = viewLifecycleOwner.lifecycleScope.launch {
            val usage = withContext(Dispatchers.IO) {
                DownloadStorageUsage.summary(targets) { DownloadStorageUsage.measure(it, refresh) }
            }
            setRefreshingSize(false)
            val context = context ?: return@launch
            // Formatter picks B / kB / MB / GB to fit the size, in the user's locale.
            val result = resources.getQuantityString(
                R.plurals.settings_download_storage_usage_summary,
                targets.size,
                Formatter.formatFileSize(context, usage.bytes),
                targets.size,
            )
            pref.summary = if (usage.unknown == 0) result else
                getString(R.string.download_size_unknown, result, usage.unknown)
        }
    }

    private fun setRefreshingSize(active: Boolean) {
        refreshingSize = active
        findPreference<Preference>("download_remeasure")?.setTitle(
            if (active) R.string.cancel else R.string.download_remeasure
        )
    }

    fun onUpdateDownloadLocation() {
        val file = DownloadSettings.getDownloadLocation()
        if (mDownloadLocation != null) {
            if (file != null) {
                mDownloadLocation!!.summary = file.uri.toString()
            } else {
                mDownloadLocation!!.setSummary(R.string.settings_download_invalid_download_location)
            }
        }
    }

    override fun onPreferenceClick(preference: Preference): Boolean {
        val key = preference.key
        when (key) {
            KEY_EXPORT_DOWNLOAD_ITEMS -> {
                exportDownloadItems()
                return true
            }
            KEY_IMPORT_DOWNLOAD_ITEMS -> {
                importDownloadItems()
                return true
            }
            KEY_CLEAN_INVALID_DOWNLOAD -> {
                AlertDialog.Builder(requireActivity())
                    .setTitle(R.string.settings_download_clean_invalid_download)
                    .setMessage(R.string.settings_download_clean_invalid_download_confirm)
                    .setPositiveButton(android.R.string.ok) { _, _ -> executeCleanInvalidDownload() }
                    .setNegativeButton(android.R.string.cancel, null)
                    .show()
                return true
            }
        }
        return false
    }

    private fun exportDownloadItems() {
        val list = ServiceRegistry.dataModule.downloadManager.downloadInfoList
        if (list.isEmpty()) {
            Toast.makeText(activity, R.string.settings_download_export_no_items, Toast.LENGTH_SHORT).show()
            return
        }

        val dir = DownloadSettings.getDownloadLocation()
        if (dir == null) {
            Toast.makeText(activity, R.string.settings_download_invalid_download_location, Toast.LENGTH_SHORT).show()
            return
        }

        val sdf = SimpleDateFormat("yyyy-MM-dd-HH-mm-ss", Locale.US)
        val fileName = "lrreader-download-${sdf.format(Date())}.csv"

        // Creating the file and streaming the whole list out can be slow for a
        // large download list — do the IO off the main thread, report on main.
        viewLifecycleOwner.lifecycleScope.launch {
            val savedUri = withContext(Dispatchers.IO) {
                try {
                    val file = dir.createFile(fileName) ?: return@withContext null
                    file.openOutputStream().use { os ->
                        os.write(DownloadManager.DOWNLOAD_INFO_HEADER.toByteArray(StandardCharsets.UTF_8))
                        for (gi in list) {
                            // 20-column wire format defined in DownloadListCsv; kept stable so
                            // CSV files exported by older versions still import via archiveFromCsvLine().
                            os.write(gi.toCSV().toByteArray(StandardCharsets.UTF_8))
                        }
                    }
                    file.uri.toString()
                } catch (e: IOException) {
                    null
                }
            }
            if (savedUri != null) {
                Toast.makeText(
                    activity,
                    getString(R.string.settings_download_export_succeed, savedUri),
                    Toast.LENGTH_SHORT
                ).show()
            } else {
                Toast.makeText(activity, R.string.settings_download_export_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun importDownloadItems() {
        val intent = Intent(Intent.ACTION_GET_CONTENT)
        intent.type = "*/*"
        // Exported lists are .csv; providers label those text/csv,
        // text/comma-separated-values, application/csv or text/plain.
        intent.putExtra(Intent.EXTRA_MIME_TYPES, CSV_MIME_TYPES)
        try {
            importFileLauncher.launch(intent)
        } catch (e: Throwable) {
            ExceptionUtils.throwIfFatal(e)
            Toast.makeText(activity, com.lanraragi.framework.R.string.error_cant_find_activity, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean {
        val key = preference.key
        if (key == DownloadSettings.KEY_MEDIA_SCAN) {
            if (newValue is Boolean) {
                val downloadLocation = DownloadSettings.getDownloadLocation()
                if (newValue) {
                    NoMediaFiles.remove(downloadLocation)
                    triggerMediaScan(downloadLocation)
                } else {
                    NoMediaFiles.ensure(downloadLocation)
                }
            }
            return true
        }
        return false
    }

    // --- Import download task ---

    @Suppress("DEPRECATION")
    private fun executeImportDownload(uri: Uri?) {
        if (activity == null || uri == null) return

        val dialog = ProgressDialog(activity)
        dialog.setTitle(R.string.settings_download_import_items)
        dialog.isIndeterminate = false
        dialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
        dialog.setCancelable(false)
        dialog.show()

        // Resolve before leaving main: requireActivity() on the IO thread
        // throws once the fragment is detached.
        val resolver = requireContext().applicationContext.contentResolver
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            var importCount = 0
            try {
                // Parse the CSV on IO; the file read is the only IO work here.
                // Streamed with a size cap, so a wrongly picked large file fails
                // fast instead of being read into memory.
                val archives = resolver.openInputStream(uri)?.use { readDownloadCsv(it) }
                    ?: return@launch

                // DownloadManager / DownloadRepository require main-thread access; the
                // facade calls persist asynchronously, so this stays cheap on the UI thread.
                val downloadManager = ServiceRegistry.dataModule.downloadManager
                importCount = withContext(Dispatchers.Main) {
                    dialog.max = archives.size
                    dialog.progress = 0
                    var count = 0
                    for (i in archives.indices) {
                        val archive = archives[i]
                        if (downloadManager.getDownloadInfo(archive.arcid) == null) {
                            downloadManager.addDownload(archive, null)
                            count++
                        }
                        dialog.progress = i + 1
                        // Re-dispatch between rows: without this the whole loop
                        // is one uninterrupted main-thread block, the progress
                        // bar never repaints, and a multi-thousand-row CSV
                        // risks an ANR. (The manager calls themselves must
                        // stay on the main thread — assertMainThread.)
                        yield()
                    }
                    count
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Provider failures (SecurityException on a revoked grant), a
                // too-large or unreadable file: report "import failed", not a crash.
                Log.e(TAG, "Download list import failed", e)
            } finally {
                // Also on cancellation, so the non-cancelable dialog never sticks.
                val result = importCount
                mainHandler.post { dismissAndShowResult(dialog, result) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun dismissAndShowResult(dialog: ProgressDialog, result: Int) {
        // Dismiss even when detached: a fragment whose view went away while its
        // own activity lives on would otherwise leave the dialog up for good.
        try {
            if (dialog.isShowing) dialog.dismiss()
        } catch (e: IllegalArgumentException) {
            ExceptionUtils.throwIfFatal(e)
        }
        if (isAdded && activity != null) {
            if (result > 0) {
                updateStorageUsage()
                Toast.makeText(
                    activity,
                    resources.getQuantityString(
                        R.plurals.settings_download_import_succeed, result, result
                    ),
                    Toast.LENGTH_LONG
                ).show()
            } else {
                Toast.makeText(activity, R.string.settings_download_import_failed, Toast.LENGTH_SHORT).show()
            }
        }
    }

    // --- Clean invalid download task ---

    /** Progress dialog of the running clean; dropped with the view (never leaked). */
    @Suppress("DEPRECATION")
    private var cleanDialog: ProgressDialog? = null

    /**
     * Deletes empty directories in the download location. The scan runs in
     * [InvalidDownloadCleaner] on the process scope (a rotation neither
     * cancels it nor loses its result);
     * the dialog belongs to this view and is dismissed with it, and the
     * result toast uses the application context.
     */
    @Suppress("DEPRECATION")
    private fun executeCleanInvalidDownload() {
        val host = activity ?: return
        val appContext = host.applicationContext

        val dialog = ProgressDialog(host)
        dialog.setTitle(R.string.settings_download_cleaning)
        dialog.isIndeterminate = false
        dialog.setProgressStyle(ProgressDialog.STYLE_HORIZONTAL)
        dialog.setCancelable(false)
        dialog.show()
        cleanDialog = dialog

        InvalidDownloadCleaner.default.start(object : InvalidDownloadCleaner.Listener {
            override fun onTotal(total: Int) {
                mainHandler.post { if (cleanDialog === dialog) { dialog.max = total; dialog.progress = 0 } }
            }

            override fun onProgress(checked: Int) {
                mainHandler.post { if (cleanDialog === dialog) dialog.progress = checked }
            }

            override fun onDone(removed: Int) {
                mainHandler.post { finishClean(dialog, appContext, removed) }
            }
        })
    }

    @Suppress("DEPRECATION")
    private fun finishClean(dialog: ProgressDialog, appContext: Context, result: Int) {
        if (cleanDialog === dialog) {
            cleanDialog = null
            try {
                if (dialog.isShowing) dialog.dismiss()
            } catch (e: IllegalArgumentException) {
                ExceptionUtils.throwIfFatal(e)
            }
        }
        if (result > 0) {
            if (view != null) updateStorageUsage()
            Toast.makeText(
                appContext,
                appContext.resources.getQuantityString(
                    R.plurals.settings_download_clean_invalid_done, result, result
                ),
                Toast.LENGTH_LONG
            ).show()
        } else {
            Toast.makeText(appContext, R.string.settings_download_clean_invalid_no_invalid, Toast.LENGTH_SHORT).show()
        }
    }

    @Suppress("DEPRECATION")
    override fun onDestroyView() {
        cleanDialog?.let { dialog ->
            try {
                if (dialog.isShowing) dialog.dismiss()
            } catch (e: IllegalArgumentException) {
                ExceptionUtils.throwIfFatal(e)
            }
        }
        cleanDialog = null
        super.onDestroyView()
    }

    /**
     * Trigger MediaStore re-scan for all image files in the download directory.
     */
    private fun triggerMediaScan(downloadLocation: StorageFile?) {
        if (downloadLocation == null) {
            return
        }
        val activityRef = activity ?: return
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            val paths = mutableListOf<String>()
            collectImagePaths(downloadLocation, paths)
            if (paths.isNotEmpty()) {
                MediaScannerConnection.scanFile(
                    activityRef.applicationContext,
                    paths.toTypedArray(),
                    null,
                    null
                )
            }
        }
    }

    private fun collectImagePaths(dir: StorageFile?, paths: MutableList<String>) {
        if (dir == null || !dir.isDirectory) {
            return
        }
        val files = dir.listFiles() ?: return
        for (f in files) {
            if (f.isDirectory) {
                collectImagePaths(f, paths)
            } else {
                val lower = f.name.lowercase()
                if (lower.endsWith(".jpg") || lower.endsWith(".jpeg") ||
                    lower.endsWith(".png") || lower.endsWith(".gif") ||
                    lower.endsWith(".webp")
                ) {
                    paths.add(f.file.path)
                }
            }
        }
    }

    companion object {
        private const val TAG = "DownloadFragment"

        const val KEY_DOWNLOAD_LOCATION = "download_location"
        const val KEY_DOWNLOAD_STORAGE_USAGE = "download_storage_usage"
        const val KEY_EXPORT_DOWNLOAD_ITEMS = "export_download_items"
        const val KEY_IMPORT_DOWNLOAD_ITEMS = "import_download_items"
        const val KEY_CLEAN_INVALID_DOWNLOAD = "clean_invalid_download"

        private val mainHandler = Handler(Looper.getMainLooper())

        private val CSV_MIME_TYPES = arrayOf(
            "text/csv", "text/comma-separated-values", "application/csv", "text/plain"
        )
    }
}
