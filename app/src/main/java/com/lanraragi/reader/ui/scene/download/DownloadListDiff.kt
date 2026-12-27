package com.lanraragi.reader.ui.scene.download

import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListUpdateCallback
import com.lanraragi.reader.dao.DownloadInfo

/**
 * Turns a Downloads list change into adapter notifications on the main
 * thread without letting DiffUtil's cost run away (audit PERF-09 / C17).
 *
 * DiffUtil costs O((N + M) * D) for D edits. The everyday changes — a row
 * changing state, one download added or removed — are a handful of edits
 * and diff in well under a millisecond even at thousands of rows. A
 * whole-list rewrite (another label, another sort order) makes D ~ N: a
 * 5000-row list then took a quarter of a second on a desktop JVM, several
 * times that on a phone. So a long list whose change is estimated to be
 * large skips the diff and is replaced as two range notifications, the way
 * The gallery list handles deep lists; such a change shows a different list
 * anyway, so losing per-row animations and the scroll anchor is expected.
 *
 * The diff stays on the main thread on purpose: the adapter reads the
 * view model's live list, so a diff dispatched later would leave the
 * adapter's item count changed with no notification in between.
 */
internal object DownloadListDiff {

    /** Lists up to this size are always diffed. */
    const val MAX_ALWAYS_DIFF = 200

    /** Past [MAX_ALWAYS_DIFF] rows, a change estimated above this many edits is replaced, not diffed. */
    const val MAX_DIFFED_EDITS = 64

    fun dispatch(old: List<DownloadInfo>, new: List<DownloadInfo>, target: ListUpdateCallback) {
        if (maxOf(old.size, new.size) > MAX_ALWAYS_DIFF && editEstimate(old, new) > MAX_DIFFED_EDITS) {
            if (old.isNotEmpty()) target.onRemoved(0, old.size)
            if (new.isNotEmpty()) target.onInserted(0, new.size)
            return
        }
        DiffUtil.calculateDiff(DownloadInfoDiffCallback(old, new)).dispatchUpdatesTo(target)
    }

    /**
     * Trim unchanged ends (including the common state-only update). Among the
     * remaining unique archive IDs, a longest increasing subsequence of their
     * old positions can stay in order. Each other shared ID costs one move.
     */
    fun editEstimate(old: List<DownloadInfo>, new: List<DownloadInfo>): Int {
        var first = 0
        var before = old.size
        var after = new.size
        while (first < minOf(before, after) && old[first].rowKey == new[first].rowKey) first++
        while (first < minOf(before, after) && old[before - 1].rowKey == new[after - 1].rowKey) {
            before--
            after--
        }
        val total = before - first + after - first
        if (first == before || first == after) return total

        val positions = HashMap<String, Int>(before - first)
        for (i in first until before) positions[old[i].rowKey] = i
        val tails = IntArray(minOf(before, after) - first)
        var shared = 0
        var length = 0
        for (i in first until after) {
            val position = positions[new[i].rowKey] ?: continue
            shared++
            val found = tails.binarySearch(position, 0, length)
            val slot = if (found < 0) found.inv() else found
            tails[slot] = position
            if (slot == length) length++
        }
        // Insertions + removals + moves = (total - 2*shared) + (shared - length).
        return total - shared - length
    }
}
