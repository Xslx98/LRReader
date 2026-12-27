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
package com.lanraragi.reader.ui.scene.download

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import android.widget.Toast
import androidx.annotation.VisibleForTesting
import androidx.appcompat.app.AlertDialog
import androidx.core.content.res.ResourcesCompat
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.lanraragi.reader.R
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.download.DownloadService
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.settings.DownloadSettings
import com.lanraragi.reader.ui.GalleryOpenHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.lanraragi.reader.ui.scene.download.part.DownloadAdapter.Companion.DRAG_ENABLE
import com.lanraragi.reader.widget.list.EasyRecyclerView
import com.lanraragi.framework.widget.FabLayout

/**
 * Manages batch/bulk operations (start, stop, delete, move, random, drag toggle)
 * for the secondary FAB buttons. Extracted from DownloadsScene (W11-3).
 */
internal class DownloadBatchOpsHelper(
    private val callback: Callback,
    /** Builds the reader intent off Main (local copy vs streaming); a seam for tests. */
    private val readIntentBuilder: suspend (Context, Archive, Boolean) -> Intent = { context, archive, complete ->
        GalleryOpenHelper.buildReadIntent(context, archive, knownComplete = complete)
    },
) {

    interface Callback {
        val ehContext: Context?
        val activity2: Activity?
        val viewModel: DownloadsViewModel
        val mList: List<DownloadInfo>?
        val mRecyclerView: EasyRecyclerView?
        val mFabLayout: FabLayout?
        val viewLifecycleOwner: LifecycleOwner
        fun positionInList(position: Int): Int
        fun onClickPrimaryFab(view: FabLayout, fab: FloatingActionButton?)
        fun launchGallery(intent: Intent)
        fun openTankCard(info: DownloadInfo)
        fun getResources(): android.content.res.Resources

        /** The list's multi-select; null before the view (tests). */
        val selection: DownloadSelectionHelper? get() = null

        /** The arcid of the row at page position [position], or null. */
        fun keyAt(position: Int): String? = null

        /** Asks for POST_NOTIFICATIONS before a batch start; a no-op in tests. */
        fun requestNotificationPermissionForDownloads() = Unit
    }

    fun startAll(activity: Activity) {
        val intent = Intent(activity, DownloadService::class.java)
        intent.action = DownloadService.ACTION_START_ALL
        activity.startService(intent)
    }

    fun stopAll() {
        callback.viewModel.stopAllDownloads()
    }

    fun resetReadingProgress(searching: Boolean) {
        val context = callback.ehContext ?: return
        if (searching) {
            Toast.makeText(context, R.string.download_searching, Toast.LENGTH_LONG).show()
            return
        }
        AlertDialog.Builder(context)
            .setMessage(R.string.reset_reading_progress_message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                callback.viewModel.resetAllReadingProgress()
            }.show()
    }

    /**
     * Handles a secondary FAB click at the given [position].
     * Positions: 0=CheckAll, 1=Start, 2=Stop, 3=Delete, 4=Move, 5=Random, 6=DragToggle.
     */
    fun onClickSecondaryFab(fab: FloatingActionButton, position: Int) {
        val recyclerView = callback.mRecyclerView ?: return
        val context = callback.ehContext ?: return
        val act = callback.activity2 ?: return
        val list = callback.mList ?: return

        val selection = callback.selection ?: return
        if (position == 0) {
            // Select all: every row of the page shown.
            val count = recyclerView.adapter?.itemCount ?: 0
            selection.selectAll((0 until count).mapNotNull(callback::keyAt))
            return
        }

        // In list order, once per arcid.
        val checked = selection.checkedKeys
        val selected = list.filter { it.rowKey in checked }.distinctBy { it.rowKey }
        // A checked tank card stands for its member rows (spec 2026-09-21
        // §4); the TANK_ id itself never reaches the service or scheduler.
        val expanded = DownloadBatchSelection.expand(selected) { callback.viewModel.tankMembersOf(it) }

        when (position) {
            1 -> { // Start
                callback.requestNotificationPermissionForDownloads()
                if (expanded.controls.isNotEmpty()) startRange(expanded.controls, act)
                selection.exit()
            }
            2 -> { // Stop
                if (expanded.controls.isNotEmpty()) stopRange(expanded.controls)
                selection.exit()
            }
            3 -> { // Delete
                val infos = expanded.infos
                val arcids = expanded.arcids
                deleteRange(context, infos, arcids) { deleteFiles ->
                    selection.exit()
                    callback.viewModel.deleteRangeDownloads(
                        infos, arcids, deleteFiles, expanded.cardIds, expanded.rowsOnly.map { it.arcid }.toSet()
                    )
                }
            }
            4 -> { // Move — cards have no label home (no group-row label column)
                if (expanded.hasCards) {
                    Toast.makeText(context, R.string.batch_move_tank_unsupported, Toast.LENGTH_SHORT).show()
                }
                val infos = expanded.rowsOnly
                if (infos.isEmpty()) return
                moveRange(context, infos) { label ->
                    selection.exit()
                    callback.viewModel.moveDownloads(infos, label)
                }
            }
            5 -> { // Random
                if (list.isEmpty()) return
                callback.mFabLayout?.let { callback.onClickPrimaryFab(it, null) }
                viewRandom(list)
            }
            6 -> { // Drag toggle
                setDragEnable(fab)
            }
        }
    }

    private fun startRange(arcidList: List<String>, activity: Activity) {
        if (arcidList.isEmpty()) return
        val intent = Intent(activity, DownloadService::class.java)
        intent.action = DownloadService.ACTION_START_RANGE
        intent.putStringArrayListExtra(DownloadService.KEY_ARCID_LIST, ArrayList(arcidList))
        activity.startService(intent)
    }

    private fun stopRange(arcidList: List<String>) {
        if (arcidList.isEmpty()) return
        callback.viewModel.stopRangeDownloads(arcidList)
    }

    private fun deleteRange(
        context: Context,
        downloadInfoList: List<DownloadInfo>,
        arcidList: List<String>,
        onConfirmed: (Boolean) -> Unit
    ) {
        if (downloadInfoList.isEmpty()) return
        DownloadLabelHelper.showDeleteRangeDialog(context, arcidList.size) { deleteFiles ->
            onConfirmed(deleteFiles)
        }
    }

    private fun moveRange(context: Context, downloadInfoList: List<DownloadInfo>, onLabelSelected: (String?) -> Unit) {
        if (downloadInfoList.isEmpty()) return
        DownloadLabelHelper.showMoveDialog(context) { label ->
            onLabelSelected(label)
        }
    }

    @VisibleForTesting
    internal fun viewRandom(list: List<DownloadInfo>, choose: (Int) -> Int = { kotlin.random.Random.nextInt(it) }): Job? {
        if (list.isEmpty()) return null
        val activity = callback.activity2 ?: return null
        val downloadInfo = list[choose(list.size)]
        if (isTankoubonId(downloadInfo.arcid)) {
            return callback.viewLifecycleOwner.lifecycleScope.launch { callback.openTankCard(downloadInfo) }
        }

        // Route through GalleryOpenHelper so a fully-downloaded archive opens from local
        // files (and works offline) instead of always streaming from the server.
        val archive = downloadInfo.toArchive()
        val knownComplete = downloadInfo.state == DownloadState.FINISH
        // View-scoped like DownloadGalleryOpenHelper: launchGallery uses the
        // scene's ActivityResultLauncher, which is unregistered once the scene
        // is gone — launching it from the activity scope after the IO step
        // would throw if the user left meanwhile.
        return callback.viewLifecycleOwner.lifecycleScope.launch {
            try {
                val intent = withContext(Dispatchers.IO) {
                    readIntentBuilder(activity, archive, knownComplete)
                }
                callback.launchGallery(intent)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("DownloadBatchOps", "Failed to build random read intent", e)
            }
        }
    }

    private fun setDragEnable(fab: FloatingActionButton) {
        DRAG_ENABLE = !DRAG_ENABLE
        DownloadSettings.setDragDownloadGallery(DRAG_ENABLE)
        val context = callback.ehContext ?: return
        if (DRAG_ENABLE) {
            fab.setImageDrawable(ResourcesCompat.getDrawable(callback.getResources(), R.drawable.v_mobile_hand_left_x24, context.theme))
        } else {
            fab.setImageDrawable(ResourcesCompat.getDrawable(callback.getResources(), R.drawable.v_mobile_hand_left_off_x24, context.theme))
        }
    }
}
