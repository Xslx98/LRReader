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

package com.lanraragi.reader.download

import android.os.Handler
import android.os.Looper
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.framework.util.MathUtils

/**
 * Calculates and reports download speed and remaining time on a 2-second interval.
 * Extracted from DownloadManager to give it a single responsibility.
 *
 * Callbacks are supplied via [Callback] so this class does not need a
 * direct reference to DownloadManager.
 *
 * All accounting is sliced per arcid (DL-15): concurrent downloads share this
 * tracker, page indices repeat across archives, and a shared byte counter
 * would attribute the sum of every task's traffic to a single task.
 * Worker events and [run] both execute on the main thread, so the maps need
 * no synchronization.
 *
 * A downloaded tank also gets a speed of its own, published under its tank
 * id: its card shows the whole tank. Members are often small chapters that
 * finish within one tick on a LAN, so their own slices are dropped before
 * any tick publishes them and the card's sum of member speeds read 0 B/S
 * for the whole download (owner's report, 2026-12-06). The tank slice
 * accumulates every member's bytes, finished members' included.
 */
internal class DownloadSpeedTracker(
    private val callback: Callback,
    // No default: every construction site must thread the shared tracker (see
    // DownloadScheduler's matching note).
    private val progressTracker: DownloadProgressTracker
) : Runnable {

    private val handler = Handler(Looper.getMainLooper())

    /** Supplies the data DownloadSpeedTracker needs from DownloadManager. */
    interface Callback {
        /** @return a snapshot of all currently-active tasks (empty if idle). */
        fun getActiveTasks(): List<DownloadInfo>

        /** @return the active DownloadListener (may be null). */
        fun getDownloadListener(): DownloadListener?

        /** @return the id of the downloaded tank [arcid] belongs to, or null for a standalone archive. */
        fun tankIdFor(arcid: String): String? = null
    }

    private var stopped = true

    private val bytesReadMap = HashMap<String, Long>()
    private val oldSpeedMap = HashMap<String, Long>()
    private val contentLengthMaps = HashMap<String, HashMap<Int, Long>>()
    private val receivedSizeMaps = HashMap<String, HashMap<Int, Long>>()

    /** Tank id → bytes since the last tick, over all of its members. */
    private val tankBytesMap = HashMap<String, Long>()

    /** Tank id → smoothed speed; its keys are the tanks with a published speed. */
    private val tankOldSpeedMap = HashMap<String, Long>()

    fun start() {
        if (stopped) {
            stopped = false
            handler.post(this)
        }
    }

    fun stop() {
        if (!stopped) {
            stopped = true
            bytesReadMap.clear()
            oldSpeedMap.clear()
            contentLengthMaps.clear()
            receivedSizeMaps.clear()
            for (tankId in tankOldSpeedMap.keys) progressTracker.clear(tankId)
            tankBytesMap.clear()
            tankOldSpeedMap.clear()
            handler.removeCallbacks(this)
        }
    }

    fun onDownload(arcid: String, index: Int, contentLength: Long, receivedSize: Long, bytesRead: Int) {
        contentLengthMaps.getOrPut(arcid) { HashMap() }[index] = contentLength
        receivedSizeMaps.getOrPut(arcid) { HashMap() }[index] = receivedSize
        bytesReadMap[arcid] = (bytesReadMap[arcid] ?: 0L) + bytesRead
        callback.tankIdFor(arcid)?.let { tankBytesMap[it] = (tankBytesMap[it] ?: 0L) + bytesRead }
    }

    fun onDone(arcid: String, index: Int) {
        contentLengthMaps[arcid]?.remove(index)
        receivedSizeMaps[arcid]?.remove(index)
    }

    /**
     * Drops one archive's page maps; other in-flight tasks keep their
     * accounting. The byte/speed slices survive (legacy contract — cleared
     * by [stop] once every task is done): the scheduler removes the task
     * from the active list in the same dispatch, so they feed no tick.
     */
    fun onFinish(arcid: String) {
        contentLengthMaps.remove(arcid)
        receivedSizeMaps.remove(arcid)
    }

    /**
     * Byte-level fraction of this archive's in-flight pages:
     * Σ min(received/len, 1) over pages currently in the maps. Pages with
     * unknown content length (<=0) contribute 0. O(in-flight pages) — cheap
     * enough for page-event dispatch as well as the tick.
     */
    fun partialFor(arcid: String): Float {
        val contentLengths = contentLengthMaps[arcid] ?: return 0f
        val receivedSizes = receivedSizeMaps[arcid]
        var partial = 0f
        for ((index, contentLength) in contentLengths) {
            if (contentLength <= 0L) continue
            val received = receivedSizes?.get(index) ?: 0L
            partial += received.coerceIn(0L, contentLength).toFloat() / contentLength
        }
        return partial
    }

    override fun run() {
        val active = callback.getActiveTasks()
        for (info in active) {
            tick(info)
        }
        tickTanks(active)

        if (!stopped) {
            handler.postDelayed(this, 2000)
        }
    }

    /**
     * Publishes each downloading tank's speed under its tank id. A tank with
     * no member left in flight drops its entry, so a later download of it
     * starts from zero instead of a stale speed.
     */
    private fun tickTanks(active: List<DownloadInfo>) {
        val live = HashSet<String>()
        for (info in active) callback.tankIdFor(info.arcid)?.let { live.add(it) }
        for (tankId in live) {
            val speed = smoothed(tankOldSpeedMap[tankId], (tankBytesMap[tankId] ?: 0L) / 2)
            tankOldSpeedMap[tankId] = speed
            tankBytesMap[tankId] = 0L
            progressTracker.update(tankId, speed = speed)
        }
        val gone = tankOldSpeedMap.keys - live
        for (tankId in gone) {
            tankOldSpeedMap.remove(tankId)
            tankBytesMap.remove(tankId)
            progressTracker.clear(tankId)
        }
    }

    private fun smoothed(oldSpeed: Long?, newSpeed: Long): Long =
        if (oldSpeed == null) newSpeed else MathUtils.lerp(oldSpeed.toFloat(), newSpeed.toFloat(), 0.75f).toLong()

    private fun tick(info: DownloadInfo) {
        val arcid = info.arcid
        val snap = progressTracker.snapshot(arcid)
        val total = snap?.total ?: -1
        val downloaded = snap?.downloaded ?: 0

        val newSpeed = smoothed(oldSpeedMap[arcid], (bytesReadMap[arcid] ?: 0L) / 2)
        oldSpeedMap[arcid] = newSpeed
        bytesReadMap[arcid] = 0L

        // Remaining time; null keeps the prior value (legacy behaviour when
        // the maps yield downloadingCount==0, preserved post-W35-3c).
        val remaining: Long? = if (total <= 0) {
            -1L
        } else if (newSpeed == 0L) {
            300L * 24L * 60L * 60L * 1000L
        } else {
            val contentLengths = contentLengthMaps[arcid].orEmpty()
            val receivedSizes = receivedSizeMaps[arcid].orEmpty()
            var downloadingCount = 0
            var downloadingContentLengthSum = 0L
            var totalSize = 0L
            for ((index, contentLength) in contentLengths) {
                downloadingCount++
                downloadingContentLengthSum += contentLength
                totalSize += contentLength - (receivedSizes[index] ?: 0L)
            }
            if (downloadingCount != 0) {
                totalSize += downloadingContentLengthSum *
                    (total - downloaded - downloadingCount) / downloadingCount
                totalSize / newSpeed * 1000
            } else {
                null
            }
        }

        // One consolidated write per tick (was two): speed + remaining +
        // byte-level page fraction share a single StateFlow emission, so the
        // UI budget stays at one PAYLOAD_PROGRESS rebind per row per tick.
        progressTracker.update(
            arcid,
            speed = newSpeed,
            remaining = remaining,
            partialPages = partialFor(arcid)
        )

        callback.getDownloadListener()?.onDownload(info)
    }
}
