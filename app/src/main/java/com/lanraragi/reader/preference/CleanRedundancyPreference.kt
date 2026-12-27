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

package com.lanraragi.reader.preference

import android.content.Context
import android.util.AttributeSet
import android.util.Log
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.preference.Preference
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.lanraragi.reader.download.RedundantDownloadScanner.Candidate
import com.lanraragi.reader.util.suspendRunCatching
import java.io.IOException
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.download.RedundantDownloadScanner
import com.lanraragi.reader.settings.DownloadSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Clear download redundancy": scans the download location for
 * directories that belong to no download ([RedundantDownloadScanner]),
 * then asks before deleting — listing every candidate — so a scan bug
 * can never silently delete downloads again.
 */
class CleanRedundancyPreference : Preference {

    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(context, attrs, defStyleAttr)

    internal var owner: LifecycleOwner? = null
    private var dialog: AlertDialog? = null

    override fun onDetached() {
        dialog?.dismiss()
        dialog = null
        owner = null
        super.onDetached()
    }

    override fun onClick() {
        val host = owner ?: return
        if (!isEnabled || dialog?.isShowing == true) return
        val scanner = RedundantDownloadScanner(ServiceRegistry.dataModule.downloadDbRepository)
        isEnabled = false
        host.lifecycleScope.launch {
            val items = try {
                suspendRunCatching {
                    withContext(ServiceRegistry.coroutineModule.ioDispatcher) {
                        scanner.scan(DownloadSettings.getDownloadLocation() ?: throw IOException("No download root"))
                    }
                }.getOrNull()
            } finally {
                isEnabled = true
            }
            if (owner !== host || !host.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
            when {
                items == null -> Toast.makeText(context, R.string.error_reading_failed, Toast.LENGTH_SHORT).show()
                items.isEmpty() -> Toast.makeText(
                    context, R.string.settings_download_clean_redundancy_no_redundancy, Toast.LENGTH_SHORT
                ).show()
                else -> confirmDelete(scanner, items)
            }
        }
    }

    private fun confirmDelete(scanner: RedundantDownloadScanner, items: List<Candidate>) {
        val selected = BooleanArray(items.size) { items[it].suggested }
        val names = items.map {
            when {
                it.suggested -> it.name
                it.unreadable -> "[${context.getString(R.string.cleanup_unreadable)}] ${it.name}"
                else -> "[${context.getString(R.string.cleanup_unknown)}] ${it.name}"
            }
        }.toTypedArray()
        dialog = AlertDialog.Builder(context)
            .setTitle(title)
            .setMultiChoiceItems(names, selected) { d, index, checked ->
                val allowed = checked && !items[index].unreadable
                selected[index] = allowed
                if (checked && !allowed) (d as AlertDialog).listView.setItemChecked(index, false)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.batch_delete) { _, _ ->
                delete(scanner, items.filterIndexed { i, _ -> selected[i] })
            }
            .show()
    }

    private fun delete(scanner: RedundantDownloadScanner, items: List<Candidate>) {
        val app = context.applicationContext
        ServiceRegistry.coroutineModule.ioScope.launch {
            var deleted = 0
            var failed = 0
            for (item in items) {
                val result = suspendRunCatching {
                    scanner.deleteIfUnclaimed(item, DownloadSettings::getDownloadLocation) { id ->
                        withContext(Dispatchers.Main) { ServiceRegistry.dataModule.downloadManager.getDownloadInfo(id) != null }
                    }
                }.getOrElse {
                    Log.e("CleanRedundancy", "Cleanup failed", it)
                    false
                }
                when (result) {
                    true -> deleted++
                    false -> failed++
                    null -> Unit
                }
            }
            withContext(Dispatchers.Main) {
                val skipped = items.size - deleted - failed
                val message = app.getString(R.string.settings_download_clean_redundancy_done, deleted, skipped, failed)
                Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            }
        }
    }
}
