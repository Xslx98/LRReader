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

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.activity.result.ActivityResult
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.reading.ReadingContext
import com.lanraragi.reader.reading.ReadingContextStore
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.ui.GalleryActivity
import com.lanraragi.reader.ui.GalleryOpenHelper
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.widget.list.EasyRecyclerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A page offset can change between binding and a click, even when the index still fits. */
internal fun List<DownloadInfo>.boundRow(index: Int, boundRowKey: String?): DownloadInfo? =
    getOrNull(index)?.takeIf { it.rowKey == boundRowKey }

/**
 * Handles gallery item click + read-process update after returning from
 * [GalleryActivity]. Extracted from [DownloadsScene] (W16-1).
 */
internal class DownloadGalleryOpenHelper(private val callback: Callback) {

    interface Callback {
        val ehContext: Context?
        val activity2: android.app.Activity?
        val viewModel: DownloadsViewModel
        val mList: List<DownloadInfo>?
        val mRecyclerView: EasyRecyclerView?
        val mAdapter: androidx.recyclerview.widget.RecyclerView.Adapter<*>?
        val viewLifecycleOwner: LifecycleOwner
        fun positionInList(position: Int): Int
        fun listIndexInPage(position: Int): Int

        /** The list's multi-select. */
        val selection: DownloadSelectionHelper?
        fun launchGallery(intent: Intent)

        /** Open the whole-tank composite session for a tank card row. */
        fun openTankCard(info: DownloadInfo)
    }

    /**
     * Handles a gallery item click. Returns true if the click was consumed.
     */
    fun onItemClick(position: Int, boundRowKey: String): Boolean {
        val activity = callback.activity2?.takeIf {
            callback.mRecyclerView != null && callback.ehContext != null && position >= 0
        } ?: return false
        val list = callback.mList ?: return false
        val index = callback.positionInList(position)
        val downloadInfo = list.boundRow(index, boundRowKey) ?: return false
        when {
            callback.selection?.toggleChecked(position) == true -> Unit
            isTankoubonId(downloadInfo.arcid) -> callback.openTankCard(downloadInfo)
            else -> openArchive(activity, list, index, downloadInfo)
        }
        return true
    }

    private fun openArchive(activity: android.app.Activity, list: List<DownloadInfo>, index: Int, downloadInfo: DownloadInfo) {
        // Use GalleryOpenHelper to prefer local files over server
        // buildReadIntent is suspend (resolves download dir from DB).
        // toArchive() zeroes pagecount, so pass the download's own state as
        // the authoritative completeness signal: only a FINISH download is a
        // complete local copy — a paused/failed/in-progress one streams.
        val archive = downloadInfo.toArchive()
        val knownComplete = downloadInfo.state == DownloadState.FINISH
        publishDownloadsContext(list, index, archive)
        callback.viewLifecycleOwner.lifecycleScope.launch {
            try {
                val readIntent = withContext(Dispatchers.IO) {
                    GalleryOpenHelper.buildReadIntent(
                        activity, archive, knownComplete = knownComplete
                    )
                }
                callback.launchGallery(readIntent)
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Failed to build read intent", e)
            }
        }
    }

    /**
     * Snapshot the forward slice of the downloads list so the reader can offer
     * "next download". Uses the same list order the UI renders. Best-effort:
     * never blocks or breaks the read flow.
     */
    private fun publishDownloadsContext(list: List<DownloadInfo>, index: Int, anchor: Archive) {
        if (index !in list.indices || list[index].arcid != anchor.arcid) return
        val forward = list.subList(index, minOf(list.size, index + ReadingContextStore.LOCAL_WINDOW))
            // Tank cards are never a standalone "next archive" target.
            .filterNot { isTankoubonId(it.arcid) }
            .map { it.toArchive() }
        ReadingContextStore.publish(
            ReadingContext.LocalList(
                kind = ReadingContext.LocalList.Kind.DOWNLOADS,
                forwardArchives = forward,
                anchorArcid = anchor.arcid,
            )
        )
    }

    /**
     * Processes the result from [GalleryActivity] and notifies the adapter of
     * the changed item.
     */
    fun updateReadProcess(result: ActivityResult) {
        if (result.resultCode != DownloadsScene.LOCAL_GALLERY_INFO_CHANGE) return

        val data = result.data ?: return
        @Suppress("DEPRECATION")
        val archive = data.getParcelableExtra<Archive>(GalleryActivity.EXTRA_RESULT_ARCHIVE) ?: return
        val arcid = archive.arcid

        val list = callback.mList ?: return
        val adapter = callback.mAdapter ?: return
        for (i in list.indices) {
            if (list[i].arcid == arcid) {
                // Skip when the row is not on the currently-displayed page:
                // with pagination, the bare modulo mapping would land on a
                // visible row's adapter position and fully rebind the wrong
                // row (same bug class fixed in dispatchProgressChanges).
                val position = callback.viewModel.adapterPositionForListIndex(i) ?: return
                adapter.notifyItemChanged(position)
                return
            }
        }
        // Item not in the full list — nothing to notify.
    }

    companion object {
        private const val TAG = "DownloadGalleryOpenHelper"
    }
}
