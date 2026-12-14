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

import android.content.Context
import android.os.Looper
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadLabel
import com.lanraragi.reader.dao.toDownloadInfoView
import com.lanraragi.reader.domain.Archive
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.util.Collections
import com.lanraragi.reader.dao.DownloadState

/**
 * Owns download collection state and DB persistence.
 *
 * ## Thread safety
 *
 * All direct access to the in-memory collections ([allInfoList], [allInfoMap],
 * [labelInfoMap], [labelList], [labelSet], [defaultInfoList])
 * MUST occur on the main thread. The contract is enforced at runtime by
 * [assertMainThread]. No synchronization wrappers are used so that iteration
 * during notification dispatch remains predictable and lock-free.
 *
 * Background callers (e.g., IO scope, [DownloadManager.syncRatingsFromServer])
 * must hop with `withContext(Dispatchers.Main)` before touching collections.
 * Background DB writes are dispatched via [scope] (IO).
 *
 * The class provides query, mutation, and label CRUD methods that
 * [DownloadManager] (facade) and the DownloadScheduler consume.
 */
class DownloadRepository(
    private val context: Context,
    private val scope: CoroutineScope,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main
) {

    // ═══════════════════════════════════════════════════════════
    // Collections — internal so DownloadManager facade can access
    // ═══════════════════════════════════════════════════════════

    /** All download info, sorted by [DATE_DESC_COMPARATOR]. */
    internal val allInfoList: MutableList<DownloadInfo> = ArrayList()

    /** O(1) lookup by arcid. Primary map for download info. */
    internal val allInfoMap: HashMap<String, DownloadInfo> = HashMap()

    /** Label string → per-label info list. Does NOT contain default (null-label) entries. */
    internal val labelInfoMap: MutableMap<String?, MutableList<DownloadInfo>> = HashMap()

    /** All labels (without the implicit default label). */
    internal val labelList: MutableList<DownloadLabel> = mutableListOf()

    /** O(1) label existence check. */
    internal val labelSet: HashSet<String> = HashSet()

    /** Infos with null (default) label. */
    internal val defaultInfoList: MutableList<DownloadInfo> = ArrayList()

    // ═══════════════════════════════════════════════════════════
    // Init lifecycle
    // ═══════════════════════════════════════════════════════════

    private val _loadState = MutableStateFlow<DownloadLoadState>(DownloadLoadState.Loading)

    /** The one record of the load; [retryLoading] moves it back to Loading. */
    val loadState: StateFlow<DownloadLoadState> = _loadState.asStateFlow()

    /** The load ended (loaded or failed); false again while a retry runs. */
    internal val initialized: Boolean get() = _loadState.value !is DownloadLoadState.Loading

    /** Suspends until the load ends, see [initialized]. */
    internal suspend fun awaitLoadEnded() {
        _loadState.first { it !is DownloadLoadState.Loading }
    }

    // ═══════════════════════════════════════════════════════════
    // Thread helpers
    // ═══════════════════════════════════════════════════════════

    internal fun assertMainThread() {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "DownloadRepository method must be called on the main thread, current: ${Thread.currentThread().name}"
        }
    }

    /**
     * Run [block] on the main (UI) thread. If the caller is already on the main
     * thread, the block executes inline; otherwise it is dispatched via
     * [mainDispatcher].
     */
    internal fun runOnMainThread(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            scope.launch(mainDispatcher) { block() }
        }
    }

    // ═══════════════════════════════════════════════════════════
    // Loading
    // ═══════════════════════════════════════════════════════════

    /**
     * Holds the result of [loadDataFromDb]'s IO phase before it is published to
     * main-thread-only collections.
     */
    internal data class LoadedDownloadData(
        val labels: List<DownloadLabel>,
        val extraSavedLabels: List<DownloadLabel>,
        val labelStrings: Set<String>,
        val allInfoList: List<DownloadInfo>,
        val labelToInfoList: Map<String?, MutableList<DownloadInfo>>
    )

    /**
     * Kick off the async DB load. On completion, [onComplete] is invoked on the
     * main thread (after collections are populated).
     */
    fun startLoading(onComplete: () -> Unit) {
        scope.launch {
            try {
                loadDataFromDb(onComplete)
            } catch (e: CancellationException) {
                Log.e(TAG, "Download data load cancelled", e)
                finishFailedLoad(onComplete, e)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load download data from DB", e)
                com.lanraragi.reader.diagnostics.DiagLog.e(TAG, "Failed to load download data from DB", e)
                com.lanraragi.reader.diagnostics.Crash.saveNonFatal(e)
                finishFailedLoad(onComplete, e)
            }
        }
    }

    /** Marks the load failed (lists empty) so awaiters never hang. */
    private fun finishFailedLoad(onComplete: () -> Unit, error: Throwable) {
        runOnMainThread {
            _loadState.value = DownloadLoadState.Failed(error)
            onComplete()
        }
    }

    /**
     * Load again after a failed [startLoading]; no-op when the last load succeeded.
     * Rows already in memory (added since the failure) are kept, not duplicated.
     */
    fun retryLoading(onComplete: () -> Unit) {
        assertMainThread()
        if (_loadState.value !is DownloadLoadState.Failed) return
        _loadState.value = DownloadLoadState.Loading
        startLoading(onComplete)
    }

    /**
     * Load labels and download info from the database.
     *
     * Runs on a background thread. The IO phase reads the DB and constructs the
     * results in local variables only. The results are then handed to the main
     * thread via [runOnMainThread], where the shared collections are populated.
     */
    private suspend fun loadDataFromDb(onComplete: () -> Unit) {
        // ── IO phase ───────────────────────────────────────────────────
        val downloadDbRepo = ServiceRegistry.dataModule.downloadDbRepository
        // Persist the reset of any WAIT/DOWNLOAD rows left over from a previous process:
        // an in-flight download cannot survive process death, so without this the
        // Room-Flow-driven list would render those ghosts as "downloading" forever.
        // The reset queue is offered back on the next foreground (A47) rather than
        // resumed silently: the user decides whether to spend the data.
        DownloadResumeBanner.markInterrupted(downloadDbRepo.resetTransientDownloadStates())
        // Tank tags are derived from the group rows; rebuild them before the rows are read.
        // A derived index: failing to write it (a full disk) must not cost the download list.
        try {
            downloadDbRepo.rebuildTankTags()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Tank tag rebuild failed; loading the downloads anyway", e)
        }
        val loadedLabels = downloadDbRepo.getAllDownloadLabels()
        val loadedInfos = downloadDbRepo.getAllDownloadInfo()

        val labelStrings: HashSet<String> = HashSet()
        for (label in loadedLabels) {
            label.label?.let { labelStrings.add(it) }
        }

        val mapDraft: LinkedHashMap<String?, MutableList<DownloadInfo>> = LinkedHashMap()
        for (label in loadedLabels) {
            mapDraft[label.label] = ArrayList()
        }

        val orphanLabelStrings: MutableList<String> = ArrayList()

        for (info in loadedInfos) {
            var list = mapDraft[info.label]
            if (list == null) {
                list = ArrayList()
                mapDraft[info.label] = list
                val infoLabel = info.label
                if (infoLabel != null && !labelStrings.contains(infoLabel)) {
                    orphanLabelStrings.add(infoLabel)
                    labelStrings.add(infoLabel)
                }
            }
            list.add(info)
        }

        val extraSavedLabels = downloadDbRepo.addDownloadLabels(orphanLabelStrings)

        val loaded = LoadedDownloadData(
            labels = loadedLabels,
            extraSavedLabels = extraSavedLabels,
            labelStrings = labelStrings,
            allInfoList = loadedInfos,
            labelToInfoList = mapDraft
        )

        // ── Main-thread publish phase ──────────────────────────────────
        runOnMainThread {
            publishLoadedData(loaded)
            onComplete()
        }
    }

    /**
     * Publish loaded DB data into the main-thread-only collections.
     * Must be called on the main thread.
     */
    internal fun publishLoadedData(loaded: LoadedDownloadData) {
        // Merge rather than append: after a failed first load ([retryLoading]) the
        // user may already have added downloads that are both in memory and in Room.
        val knownLabels = labelList.mapTo(HashSet()) { it.label }
        (loaded.labels + loaded.extraSavedLabels).filterTo(labelList) { knownLabels.add(it.label) }
        labelSet.addAll(loaded.labelStrings)

        val fresh = loaded.allInfoList.filterTo(ArrayList()) { it.arcid !in allInfoMap }
        allInfoList.addAll(fresh)
        for (info in fresh) {
            allInfoMap[info.arcid] = info
        }
        val freshSet = Collections.newSetFromMap(java.util.IdentityHashMap<DownloadInfo, Boolean>())
        freshSet.addAll(fresh)

        for ((label, list) in loaded.labelToInfoList) {
            val add = list.filter { it in freshSet }
            if (label == null) {
                // null-label downloads go into the dedicated defaultInfoList,
                // which getInfoListForLabel(null) returns.
                defaultInfoList.addAll(add)
            } else {
                labelInfoMap.getOrPut(label) { ArrayList() }.addAll(add)
            }
        }

        _loadState.value = DownloadLoadState.Loaded
    }

    // ═══════════════════════════════════════════════════════════
    // Query methods
    // ═══════════════════════════════════════════════════════════

    /**
     * Returns the info list for the given label. Null label returns [defaultInfoList].
     * Returns null if the label does not exist in [labelInfoMap].
     */
    fun getInfoListForLabel(label: String?): MutableList<DownloadInfo>? {
        return if (label == null) {
            defaultInfoList
        } else {
            labelInfoMap[label]
        }
    }

    fun containLabel(label: String?): Boolean {
        assertMainThread()
        if (label == null) return false
        return labelSet.contains(label)
    }

    fun containDownloadInfo(arcid: String): Boolean {
        assertMainThread()
        return allInfoMap.containsKey(arcid)
    }

    fun getDownloadInfo(arcid: String): DownloadInfo? {
        assertMainThread()
        return allInfoMap[arcid]
    }

    fun getDownloadState(arcid: String): DownloadState {
        assertMainThread()
        val info = allInfoMap[arcid]
        return info?.state ?: DownloadState.INVALID
    }

    fun getLabelCount(label: String?): Long {
        assertMainThread()
        // Derive live from the in-memory list so the drawer count stays correct across
        // adds, deletes, label changes, imports and reloads (a separate counter went stale).
        return getInfoListForLabel(label)?.size?.toLong() ?: 0L
    }

    // ═══════════════════════════════════════════════════════════
    // Info mutations
    // ═══════════════════════════════════════════════════════════

    /**
     * Add [info] to all collections (allInfoList, allInfoMap, per-label list).
     * Inserts at position 0 (newest-first) without sorting.
     */
    fun addInfo(info: DownloadInfo) {
        assertMainThread()
        allInfoList.add(0, info)
        allInfoMap[info.arcid] = info
        val list = getInfoListForLabel(info.label)
        list?.add(0, info)
    }

    /**
     * Add [info] to all collections using binary-insertion to maintain
     * [DATE_DESC_COMPARATOR] order in allInfoList and the per-label list.
     */
    fun addInfoSorted(info: DownloadInfo) {
        assertMainThread()
        insertSorted(allInfoList, info)
        allInfoMap[info.arcid] = info
        val list = getInfoListForLabel(info.label)
        if (list != null) {
            insertSorted(list, info)
        }
    }

    /**
     * Remove [info] from all collections.
     * Returns the index in the per-label list where it was found, or -1.
     */
    fun removeInfo(info: DownloadInfo): Int {
        assertMainThread()
        allInfoList.remove(info)
        allInfoMap.remove(info.arcid)
        val list = getInfoListForLabel(info.label)
        if (list != null) {
            val index = list.indexOf(info)
            if (index >= 0) {
                list.removeAt(index)
                return index
            }
        }
        return -1
    }

    /**
     * Batch-remove infos by arcid set. More efficient than N individual [removeInfo] calls.
     */
    fun removeInfoBatch(arcidSet: Set<String>) {
        assertMainThread()
        for (arcid in arcidSet) {
            val info = allInfoMap.remove(arcid)
            if (info != null) {
                val list = getInfoListForLabel(info.label)
                list?.remove(info)
            }
        }
        allInfoList.removeAll { it.arcid in arcidSet }
    }

    /**
     * Replace [oldInfo] with [newInfo] in all collections.
     */
    fun replaceInfo(newInfo: DownloadInfo, oldInfo: DownloadInfo) {
        assertMainThread()
        for (i in allInfoList.indices) {
            if (oldInfo.arcid == allInfoList[i].arcid) {
                allInfoList[i] = newInfo
                break
            }
        }
        val infoList = getInfoListForLabel(oldInfo.label)
        if (infoList != null) {
            for (i in infoList.indices) {
                if (oldInfo.arcid == infoList[i].arcid) {
                    infoList[i] = newInfo
                    break
                }
            }
        }
        allInfoMap.remove(oldInfo.arcid)
        allInfoMap[newInfo.arcid] = newInfo
    }

    // ═══════════════════════════════════════════════════════════
    // Batch import helpers
    // ═══════════════════════════════════════════════════════════

    /**
     * Import a batch of [DownloadInfo] objects (e.g., from file import).
     * Inserts into collections in sorted order, creates missing per-label
     * lists, and persists to DB. Returns the set of new label strings that
     * need to be persisted.
     */
    fun importInfoBatch(infos: List<DownloadInfo>): List<String> {
        assertMainThread()
        val newLabels = mutableListOf<String>()
        for (info in infos) {
            if (containDownloadInfo(info.arcid)) continue
            if (DownloadState.WAIT == info.state || DownloadState.DOWNLOAD == info.state) {
                info.state = DownloadState.NONE
            }
            var list = getInfoListForLabel(info.label)
            if (list == null) {
                list = ArrayList()
                labelInfoMap[info.label] = list
                if (!containLabel(info.label) && info.label != null) {
                    newLabels.add(info.label!!)
                }
            }
            insertSorted(list, info)
            insertSorted(allInfoList, info)
            allInfoMap[info.arcid] = info
        }
        return newLabels
    }

    /**
     * Import a batch of [DownloadLabel] objects. Skips duplicates.
     * Returns the labels that need to be persisted (not yet in labelSet).
     */
    fun importLabelBatch(labels: List<DownloadLabel>): List<DownloadLabel> {
        assertMainThread()
        val toAdd = mutableListOf<DownloadLabel>()
        for (label in labels) {
            val s = label.label
            if (!containLabel(s)) {
                labelInfoMap[s] = ArrayList()
                toAdd.add(label)
            }
        }
        return toAdd
    }

    private var lastDownloadTime = 0L

    /**
     * DOWNLOAD_TIME for a new row: now, but always after the last time handed
     * out, so rows added in one millisecond ("download selected") keep
     * distinct times. The list orders by this time alone, and a drag rotates
     * the times of the rows it spans; equal times made such a drag a no-op.
     * Main thread.
     */
    internal fun nextDownloadTime(): Long {
        assertMainThread()
        val time = maxOf(System.currentTimeMillis(), lastDownloadTime + 1)
        lastDownloadTime = time
        return time
    }

    /**
     * Add a single download (from UI). Returns the per-label list the info
     * was added to, or null if the label list was not found.
     */
    fun addSingleDownload(archive: Archive, label: String?, state: DownloadState): Pair<DownloadInfo, MutableList<DownloadInfo>>? {
        assertMainThread()
        if (containDownloadInfo(archive.arcid)) return null

        val info = archive.toDownloadInfoView()
        info.label = label
        info.state = state
        info.time = nextDownloadTime()
        info.downloadRootUri = com.lanraragi.reader.settings.DownloadSettings.getCurrentDownloadRootUri()

        val list = getInfoListForLabel(info.label)
        if (list == null) {
            Log.e(TAG, "Can't find download info list with label: $label")
            return null
        }
        list.add(0, info)
        allInfoList.add(0, info)
        allInfoMap[archive.arcid] = info
        persistInfo(info)
        return Pair(info, list)
    }

    /**
     * Add download info without notifying (for sync/import). Returns true if added.
     */
    fun addInfoOnly(archive: Archive, label: String?): Boolean {
        assertMainThread()
        if (containDownloadInfo(archive.arcid)) return false
        val info = archive.toDownloadInfoView()
        info.label = label
        info.state = DownloadState.NONE
        if (info.time == 0L) info.time = nextDownloadTime()
        if (info.downloadRootUri == null) {
            info.downloadRootUri = com.lanraragi.reader.settings.DownloadSettings.getCurrentDownloadRootUri()
        }
        val list = getInfoListForLabel(info.label) ?: run {
            Log.e(TAG, "Can't find download info list with label: $label")
            return false
        }
        list.add(0, info)
        persistInfo(info)
        allInfoMap[archive.arcid] = info
        return true
    }

    /**
     * Remove download info from collections and DB by gid.
     * Returns (info, label-list, index-in-label-list) or null.
     */
    fun deleteInfo(arcid: String): Triple<DownloadInfo, MutableList<DownloadInfo>, Int>? {
        assertMainThread()
        val info = allInfoMap[arcid] ?: return null
        allInfoList.remove(info)
        allInfoMap.remove(arcid)
        val list = getInfoListForLabel(info.label)
        val index = if (list != null) {
            val idx = list.indexOf(info)
            if (idx >= 0) list.removeAt(idx)
            idx
        } else -1
        removeInfoFromDbByArcid(arcid)
        forgetChapters(listOf(info))
        return Triple(info, list ?: ArrayList(), index)
    }

    /**
     * Remove a range of download infos from collections and DB.
     */
    /**
     * Remove [arcidSet] from memory and the DB. [dissolveTankIds] are tank
     * groups deleted with their members: the row removal and the group
     * dissolve are ONE queued transaction (audit 2026-10-04 REL-24), and a
     * failure of it reaches [onTankWriteFailed].
     */
    fun deleteInfoRange(
        arcidSet: Set<String>,
        dissolveTankIds: Collection<String> = emptyList(),
        onTankWriteFailed: () -> Unit = {},
    ) {
        assertMainThread()
        val arcidsToRemove = mutableListOf<String>()
        val removed = mutableListOf<DownloadInfo>()
        for (arcid in arcidSet) {
            val info = allInfoMap.remove(arcid)
            if (info != null) {
                arcidsToRemove.add(arcid)
                removed.add(info)
                getInfoListForLabel(info.label)?.remove(info)
            }
        }
        allInfoList.removeAll { it.arcid in arcidSet }
        forgetChapters(removed)
        if (dissolveTankIds.isNotEmpty()) {
            val tankIds = dissolveTankIds.toList()
            enqueueDbWrite("Failed to delete tank downloads", onTankWriteFailed) {
                ServiceRegistry.dataModule.downloadDbRepository
                    .removeDownloadsAndDissolveTankGroups(arcidsToRemove, tankIds)
            }
        } else if (arcidsToRemove.isNotEmpty()) {
            removeInfoBatchFromDbByArcids(arcidsToRemove)
        }
    }

    /** Removed rows give up their kept chapters; an online read brings them back. */
    private fun forgetChapters(removed: List<DownloadInfo>) {
        ServiceRegistry.dataModule.downloadReadingHooks.forgetChapters(
            removed.map { it.serverProfileId to it.arcid }
        )
    }

    /**
     * Apply [mutate] to the live row of [arcid] and persist it through the
     * ordered write queue (audit 2026-10-06b STAB-01). Main thread only, so
     * the mutation cannot race a scheduler transition and the snapshot is
     * taken in the same step.
     *
     * Returns false and writes nothing when [arcid] has no live row: the
     * row was deleted (its delete is already queued), and an upsert issued
     * now would land after that delete and bring the download back on the
     * next cold start.
     */
    fun updateInfo(arcid: String, mutate: (DownloadInfo) -> Unit): Boolean {
        assertMainThread()
        val info = allInfoMap[arcid]
        if (info == null) return false
        mutate(info)
        persistInfo(info)
        return true
    }

    /**
     * Persist a backup import after [importInfoBatch]: the new [labels],
     * then the rows of [infos] that were actually imported, as one item of
     * the ordered write queue (audit 2026-10-06b STAB-01). Rows skipped as
     * duplicates are not written — their stale backup values would
     * overwrite the live download. Saved labels are published on Main.
     */
    fun persistImport(labels: List<String>, infos: List<DownloadInfo>) {
        assertMainThread()
        val labelsToSave = labels.toList()
        val rows = infos.filter { allInfoMap[it.arcid] === it }.map { it.snapshot() }
        if (labelsToSave.isEmpty() && rows.isEmpty()) return
        enqueueDbWrite("Failed to persist imported downloads") {
            val dbRepo = ServiceRegistry.dataModule.downloadDbRepository
            val saved = labelsToSave.map { dbRepo.addDownloadLabel(it) }
            dbRepo.putDownloadInfoBatch(rows)
            if (saved.isNotEmpty()) {
                runOnMainThread {
                    for (s in saved) {
                        labelList.add(s)
                        s.label?.let { labelSet.add(it) }
                    }
                }
            }
        }
    }

    // ═══════════════════════════════════════════════════════════
    // DB persistence helpers
    // ═══════════════════════════════════════════════════════════

    /**
     * Every download-row write goes through this single-consumer queue, so
     * writes reach Room in the order they were issued. Separate `launch`es
     * on the IO pool could reorder a stop-path persist after the delete
     * that follows it, bringing a deleted download back.
     */
    private val dbWrites = Channel<suspend () -> Unit>(Channel.UNLIMITED)

    init {
        scope.launch {
            // This is the only consumer: one item failing in any way (an Error,
            // or a throwing onFailure) must not strand every later write
            // (audit 2026-10-06 L2).
            for (write in dbWrites) {
                try {
                    write()
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Log.e(TAG, "Download DB write failed", t)
                }
            }
        }
    }

    private fun enqueueDbWrite(failure: String, onFailure: () -> Unit = {}, block: suspend () -> Unit) {
        dbWrites.trySend {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.e(TAG, failure, t)
                onFailure()
            }
        }
    }

    /** Suspends until every write issued so far has been applied (tests). */
    @VisibleForTesting
    internal suspend fun awaitDbWrites() {
        val done = CompletableDeferred<Unit>()
        dbWrites.send { done.complete(Unit) }
        done.await()
    }

    /** Persist a snapshot of [info] to the downloads table, in issue order. */
    fun persistInfo(info: DownloadInfo) {
        val snapshot = info.snapshot()
        enqueueDbWrite("Failed to persist download info") {
            ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfo(snapshot)
        }
    }

    /** Remove download info from the DB by arcid, in issue order. */
    fun removeInfoFromDbByArcid(arcid: String) {
        enqueueDbWrite("Failed to remove download info from DB") {
            ServiceRegistry.dataModule.downloadDbRepository.removeDownloadInfoByArcid(arcid)
        }
    }

    /** Batch-remove download infos from the DB by arcids, in issue order. */
    fun removeInfoBatchFromDbByArcids(arcids: List<String>) {
        val snapshot = arcids.toList()
        enqueueDbWrite("Failed to batch-remove download infos from DB") {
            ServiceRegistry.dataModule.downloadDbRepository.removeDownloadInfoBatchByArcids(snapshot)
        }
    }

    /** Batch-persist snapshots of download infos, in issue order. */
    fun persistInfoBatch(list: List<DownloadInfo>) {
        val snapshots = list.map { it.snapshot() }
        enqueueDbWrite("Failed to batch-persist download infos") {
            ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfoBatch(snapshots)
        }
    }

    // ═══════════════════════════════════════════════════════════
    // Reload
    // ═══════════════════════════════════════════════════════════

    /**
     * Clear all in-memory collections and reload from DB.
     * [onComplete] is called on the main thread after reload finishes.
     *
     * The read runs as an item of the ordered write queue (audit 2026-10-06
     * N7), so every persist/delete issued before this call reaches Room first:
     * a read on its own coroutine could overtake them, dropping a new row or
     * bringing a deleted one back in memory until the next cold start.
     * Labels are not reloaded: the label table is not per server and the
     * in-memory label list is kept in step with it by the same queue.
     */
    fun reload(onComplete: () -> Unit) {
        assertMainThread()

        allInfoList.clear()
        allInfoMap.clear()
        defaultInfoList.clear()
        for ((_, value) in labelInfoMap) {
            value.clear()
        }

        enqueueDbWrite("Failed to reload download data from DB", onFailure = { runOnMainThread(onComplete) }) {
            val reloadedInfos = ServiceRegistry.dataModule.downloadDbRepository.getAllDownloadInfo()
            runOnMainThread {
                publishReloadedInfos(reloadedInfos)
                onComplete()
            }
        }
    }

    private fun publishReloadedInfos(reloadedInfos: List<DownloadInfo>) {
        for (info in reloadedInfos) {
            // A row added on the main thread while the read was queued is
            // already in memory (and its write is queued after the read).
            if (allInfoMap.containsKey(info.arcid)) continue
            allInfoList.add(info)
            allInfoMap[info.arcid] = info
            var list = getInfoListForLabel(info.label)
            if (list == null) {
                list = ArrayList()
                labelInfoMap[info.label] = list
            }
            list.add(info)
        }
    }

    // ═══════════════════════════════════════════════════════════
    // Label CRUD
    // ═══════════════════════════════════════════════════════════

    /**
     * Add a new label. Returns true if the label was added, false if it already
     * exists or is null.
     */
    fun addLabel(label: String?): Boolean {
        assertMainThread()
        if (label == null || containLabel(label)) {
            return false
        }

        val newLabel = DownloadLabel().apply {
            this.label = label
            this.time = System.currentTimeMillis()
        }
        labelList.add(newLabel)
        labelSet.add(label)
        labelInfoMap[label] = ArrayList()

        // The id is assigned inside the queued write, before any later
        // rename/delete of this label runs: those match the row by id, and
        // a main-thread hop here used to leave them a null id (a no-op).
        enqueueDbWrite("Failed to persist new label") {
            val saved = ServiceRegistry.dataModule.downloadDbRepository.addDownloadLabel(label)
            newLabel.id = saved.id
            newLabel.time = saved.time
        }

        return true
    }

    fun moveLabel(fromPosition: Int, toPosition: Int) {
        assertMainThread()
        val item = labelList.removeAt(fromPosition)
        labelList.add(toPosition, item)
        enqueueDbWrite("Failed to persist label move") {
            ServiceRegistry.dataModule.downloadDbRepository.moveDownloadLabel(fromPosition, toPosition)
        }
    }

    /**
     * Rename a label. Returns the list of affected [DownloadInfo] whose labels
     * were updated, or null if the label was not found.
     */
    fun renameLabel(from: String, to: String): List<DownloadInfo>? {
        assertMainThread()
        var rawLabel: DownloadLabel? = null
        for (raw in labelList) {
            if (from == raw.label) {
                rawLabel = raw
                raw.label = to
                break
            }
        }
        if (rawLabel == null) return null

        labelSet.remove(from)
        labelSet.add(to)

        val list = labelInfoMap.remove(from) ?: return null

        for (info in list) {
            info.label = to
        }
        labelInfoMap[to] = list

        val labelToUpdate = rawLabel
        val infosToUpdate = list.map { it.snapshot() }
        enqueueDbWrite("Failed to persist label rename") {
            ServiceRegistry.dataModule.downloadDbRepository.updateDownloadLabel(labelToUpdate)
            ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfoBatch(infosToUpdate)
        }

        return list
    }

    /**
     * Delete a label. Moves all infos with that label to the default (null) list
     * using sorted insertion. Returns the list of affected [DownloadInfo], or null
     * if the label was not found.
     */
    fun deleteLabel(label: String): List<DownloadInfo>? {
        assertMainThread()
        var removedLabel: DownloadLabel? = null
        val iterator = labelList.iterator()
        while (iterator.hasNext()) {
            val raw = iterator.next()
            if (label == raw.label) {
                removedLabel = raw
                iterator.remove()
                break
            }
        }
        if (removedLabel == null) return null

        labelSet.remove(label)

        val list = labelInfoMap.remove(label) ?: return null

        for (info in list) {
            info.label = null
            insertSorted(defaultInfoList, info)
        }

        val labelToRemove = removedLabel
        val infosToUpdate = list.map { it.snapshot() }
        enqueueDbWrite("Failed to persist label deletion") {
            ServiceRegistry.dataModule.downloadDbRepository.removeDownloadLabel(labelToRemove)
            ServiceRegistry.dataModule.downloadDbRepository.putDownloadInfoBatch(infosToUpdate)
        }

        return list
    }

    /**
     * Sets new DOWNLOAD_TIME values ([times], arcid to time) on the live
     * instances, re-sorts every in-memory list by [DATE_DESC_COMPARATOR], and
     * writes the times to Room in one transaction through the ordered queue.
     * Arcids with no live instance are still written (the DAO skips rows that
     * are not downloads).
     */
    fun applyDownloadTimes(times: Map<String, Long>) {
        assertMainThread()
        if (times.isEmpty()) return
        for ((arcid, time) in times) allInfoMap[arcid]?.time = time
        allInfoList.sortWith(DATE_DESC_COMPARATOR)
        defaultInfoList.sortWith(DATE_DESC_COMPARATOR)
        for (list in labelInfoMap.values) list.sortWith(DATE_DESC_COMPARATOR)
        val snapshot = times.toMap()
        enqueueDbWrite("Failed to persist the download order") {
            ServiceRegistry.dataModule.downloadDbRepository.updateDownloadTimes(snapshot)
        }
    }

    // ═══════════════════════════════════════════════════════════
    // Static utilities
    // ═══════════════════════════════════════════════════════════

    companion object {
        private val TAG = DownloadRepository::class.java.simpleName

        @JvmField
        val DATE_DESC_COMPARATOR: Comparator<DownloadInfo> = Comparator { lhs, rhs ->
            val dif = lhs.time - rhs.time
            when {
                dif > 0 -> -1
                dif < 0 -> 1
                else -> 0
            }
        }

        /**
         * Insert [item] into a list that is already sorted by [DATE_DESC_COMPARATOR].
         * Uses binary search to find the correct insertion point in O(log N),
         * avoiding a full O(N log N) re-sort.
         */
        internal fun insertSorted(list: MutableList<DownloadInfo>, item: DownloadInfo) {
            val index = Collections.binarySearch(list, item, DATE_DESC_COMPARATOR)
            val insertionPoint = if (index < 0) -(index + 1) else index
            list.add(insertionPoint, item)
        }
    }
}

/** Where the load of the download lists from Room stands. */
sealed interface DownloadLoadState {
    data object Loading : DownloadLoadState

    data object Loaded : DownloadLoadState

    /**
     * The load from Room failed (audit 2026-10-04 C34 / STAB-13). The
     * in-memory lists are then empty although the database may hold
     * downloads, so the Downloads screen shows an error with Retry
     * instead of "no downloads".
     */
    data class Failed(val error: Throwable) : DownloadLoadState
}
