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

import kotlinx.coroutines.flow.distinctUntilChanged

import android.content.Context
import android.os.Looper
import android.util.Log
import androidx.core.content.edit
import com.lanraragi.reader.diagnostics.Analytics
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadLabel
import com.lanraragi.reader.event.AppEventBus
import com.lanraragi.reader.event.TankSyncFailedEvent
import com.lanraragi.reader.dao.toDownloadInfoView
import com.lanraragi.reader.client.api.LRRArchiveApi
import com.lanraragi.reader.server.ServerCapabilityCache
import com.lanraragi.reader.server.resolveSourceBaseUrl
import kotlinx.coroutines.CancellationException
import com.lanraragi.reader.settings.DownloadSettings
import com.lanraragi.reader.domain.Archive

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import java.util.Collections
import com.lanraragi.reader.dao.DownloadState

/**
 * Thin facade over [DownloadRepository], [DownloadScheduler], and
 * [DownloadEventBus]. All collection state lives in [repo], all worker
 * lifecycle in [scheduler], all listener management in [eventBus].
 */
class DownloadManager(
    private val mContext: Context,
    private val scope: CoroutineScope = ServiceRegistry.coroutineModule.ioScope,
    internal val eventBus: DownloadEventBus = DownloadEventBus(),
    /** Builds each download's worker; tests pass one whose workers they can steer. */
    workerFactory: DownloadWorkerFactory = { context, info -> LRRDownloadWorker(context, info) },
) {

    internal val repo = DownloadRepository(mContext, scope)

    /**
     * In-memory per-archive progress snapshot (W35-3a, ADR-001 Option D).
     * New code should read progress via [progressFor] or subscribe to
     * `progressTracker.progressFlow` instead of reading transient fields
     * from [DownloadInfo] directly.
     */
    val progressTracker = DownloadProgressTracker()

    private val mSpeedReminder: DownloadSpeedTracker
    internal lateinit var scheduler: DownloadScheduler

    init {
        mSpeedReminder = DownloadSpeedTracker(object : DownloadSpeedTracker.Callback {
            override fun getActiveTasks(): List<DownloadInfo> = scheduler.activeTasks.toList()
            override fun getDownloadListener(): DownloadListener? = eventBus.getDownloadListener()
            override fun tankIdFor(arcid: String): String? = tankGroupFor(arcid)?.cardKey
        }, progressTracker)
        scheduler = DownloadScheduler(mContext, scope, repo, eventBus, mSpeedReminder, progressTracker, workerFactory)
        repo.startLoading {
            syncRatingsFromServer()
        }
        scope.launch {
            try {
                val db = ServiceRegistry.dataModule.downloadDbRepository
                kotlinx.coroutines.flow.combine(db.observeTankGroups(), db.observeDownloadStates()) { groups, states ->
                    val members = groups.flatMap { com.lanraragi.reader.dao.TankGroupReconciler.decode(it.memberIdsJson) }
                    groups to members.filter { states[it] == DownloadState.FINISH }
                }.distinctUntilChanged().collect { (groups, _) ->
                    val shared = TankGroupIndex.verifiedSharedOwners(groups, db)
                    tankIndex = groups.groupBy { it.serverProfileId }.mapValues { TankGroupIndex.build(it.value, shared) }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, "Tank group index collector died", e)
            }
        }
    }

    /**
     * Latest owner → arcid → downloaded-tank lookup (group-row truth), refreshed
     * from Room on every group change. Readable from any thread; the
     * download service uses it to treat a tank as ONE download unit.
     */
    @Volatile
    private var tankIndex: Map<Long, Map<String, TankGroupIndex.Ref>> = emptyMap()

    /** The downloaded tank [arcid] belongs to, or null for a standalone download. */
    fun tankGroupFor(
        arcid: String, owner: Long = getDownloadInfo(arcid)?.serverProfileId ?: 0L,
    ): TankGroupIndex.Ref? = tankIndex[owner]?.get(arcid)

    /** @return the current progress snapshot for [arcid], or null if not tracked. */
    fun progressFor(arcid: String): ProgressSnapshot? = progressTracker.snapshot(arcid)

    /**
     * After initial load from DB, fetch current ratings from the server
     * for all downloaded archives and update local DB where they differ.
     * Runs entirely in the background; UI updates via DownloadInfoListener
     * are fired for any item whose rating changed.
     */
    private fun syncRatingsFromServer() {
        scope.launch {
            try {
                val client = ServiceRegistry.networkModule.okHttpClient
                val cache = ServiceRegistry.dataModule.profileLookupCache

                // DownloadInfo is main-thread-owned: snapshot the fields this
                // sync reads on Main; the IO loop below must never touch the
                // live objects (a field read there can observe a torn state).
                val snapshots = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    repo.allInfoList.mapNotNull { info ->
                        val arcid = info.arcid ?: return@mapNotNull null
                        RatingSyncSnapshot(info, arcid, info.serverProfileId, info.rating)
                    }
                }
                if (snapshots.isEmpty()) return@launch

                // Per source profile (ratings live on the archive's source
                // server, not the active one): at most once a day, skipped
                // whole when the server is unreachable, bulk via the search
                // listing when the library is small (DownloadRatingSync).
                val prefs = mContext.getSharedPreferences(RATING_SYNC_PREFS, android.content.Context.MODE_PRIVATE)
                val now = System.currentTimeMillis()
                val sync = DownloadRatingSync(
                    probe = { url -> com.lanraragi.reader.server.probeSourceHealthy(client, url) },
                    searchPage = { url, start ->
                        val result = com.lanraragi.reader.client.api.LRRSearchApi.searchArchives(
                            client, url, filter = null, category = null, start = start,
                            sortby = null, order = null, newonly = false,
                        )
                        DownloadRatingSync.Page(result.data.map { it.arcid to it.tags }, result.recordsTotal)
                    },
                    fetchTags = { url, arcid ->
                        com.lanraragi.reader.client.api.LRRArchiveApi.getArchiveMetadata(client, url, arcid).tags
                    },
                )
                val changes = ArrayList<Pair<RatingSyncSnapshot, Float>>()
                for ((profileId, group) in snapshots.groupBy { it.serverProfileId }) {
                    val key = "last_$profileId"
                    if (now - prefs.getLong(key, 0L) < DownloadRatingSync.SYNC_INTERVAL_MS) continue
                    val baseUrl = try {
                        com.lanraragi.reader.server.resolveSourceBaseUrl(profileId, cache)
                    } catch (e: kotlinx.coroutines.CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        continue
                    }
                    val serverRatings = sync.ratings(baseUrl, group.mapTo(HashSet()) { it.arcid }) ?: continue
                    for (snap in group) {
                        val serverRating = serverRatings[snap.arcid] ?: continue
                        // Only update if server has a meaningful rating that
                        // differs from the local value. -1 = no rating tag on
                        // server, 0 = unrated locally; treat both as "unrated".
                        val localEffective = if (snap.rating <= 0) -1f else snap.rating
                        val serverEffective = if (serverRating <= 0) -1f else serverRating
                        if (serverEffective != localEffective) {
                            changes.add(snap to if (serverRating < 0) 0f else serverRating)
                        }
                    }
                    prefs.edit { putLong(key, now) }
                }

                if (changes.isEmpty()) return@launch

                // Mutate the live objects on Main; persist via the rating-only
                // update so no main-owned object is serialized from IO (the
                // old whole-object putDownloadInfo could commit a torn row —
                // e.g. a stale `state` racing a WAIT transition).
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    for ((snap, rating) in changes) snap.info.rating = rating
                }
                for ((snap, rating) in changes) {
                    ServiceRegistry.dataModule.downloadDbRepository.updateRating(snap.arcid, rating)
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                    eventBus.forEachListener { it.onChange() }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Background rating sync failed", e)
                Analytics.recordException(e)
            }
        }
    }

    /**
     * Main-thread capture of the [DownloadInfo] fields the rating sync reads
     * off-main. [info] is carried only so the Main-thread mutation step can
     * write the confirmed rating back to the live object.
     */
    private class RatingSyncSnapshot(
        val info: DownloadInfo,
        val arcid: String,
        val serverProfileId: Long,
        val rating: Float,
    )

    /** Whether the download list is loading, loaded or failed to load from the database (audit C34). */
    val loadState: kotlinx.coroutines.flow.StateFlow<DownloadLoadState> get() = repo.loadState

    /** Retries a failed load; the screens follow [loadState] and Room. */
    fun retryLoading() {
        repo.retryLoading {}
    }

    suspend fun awaitInitAsync(timeoutMs: Long = 10_000L) {
        if (repo.initialized) return
        check(Looper.myLooper() != Looper.getMainLooper()) { "awaitInitAsync() must not be called on the main thread" }
        kotlinx.coroutines.withTimeout(timeoutMs) { repo.awaitLoadEnded() }
    }

    // ── Query methods ─────────────────────────────────────────

    fun containLabel(label: String?): Boolean = repo.containLabel(label)
    fun containDownloadInfo(arcid: String): Boolean = repo.containDownloadInfo(arcid)
    fun getDownloadInfo(arcid: String): DownloadInfo? = repo.getDownloadInfo(arcid)
    fun getDownloadState(arcid: String): DownloadState = repo.getDownloadState(arcid)
    fun getLabelCount(label: String?): Long = repo.getLabelCount(label)
    val isIdle: Boolean get() = scheduler.isIdle

    /** Arcids of the downloads running right now. Main thread only. */
    val activeArcids: List<String> get() = scheduler.activeTasks.map { it.arcid }

    val labelList: List<DownloadLabel> get() { repo.assertMainThread(); return repo.labelList }
    val allDownloadInfoList: List<DownloadInfo> get() {
        repo.assertMainThread()
        return Collections.unmodifiableList(repo.allInfoList)
    }

    val defaultDownloadInfoList: List<DownloadInfo> get() {
        repo.assertMainThread()
        return Collections.unmodifiableList(repo.defaultInfoList)
    }

    val downloadInfoList: List<DownloadInfo> get() { repo.assertMainThread(); return ArrayList(repo.allInfoList) }

    fun getLabelDownloadInfoList(label: String?): List<DownloadInfo>? {
        repo.assertMainThread()
        val list = repo.labelInfoMap[label] ?: return null
        return Collections.unmodifiableList(list)
    }

    /**
     * Mutate the live download row of [arcid] on the main thread and persist
     * it in issue order with every other download-row write. Returns false
     * (nothing changed or written) when the download no longer exists, so a
     * late detail-page or rating write cannot resurrect a deleted row
     * (audit 2026-10-06b STAB-01).
     */
    fun updateDownloadInfo(arcid: String, mutate: (DownloadInfo) -> Unit): Boolean =
        repo.updateInfo(arcid, mutate)

    // ── Listener methods ──────────────────────────────────────

    /**
     * arcid -> state of every download, from Room. Screens that only show
     * whether (and how far) an archive is downloaded follow this instead of
     * listener callbacks.
     */
    fun observeDownloadStates(): kotlinx.coroutines.flow.Flow<Map<String, DownloadState>> =
        ServiceRegistry.dataModule.downloadDbRepository.observeDownloadStates()

    fun addDownloadInfoListener(listener: DownloadInfoListener) { eventBus.addDownloadInfoListener(listener) }
    fun removeDownloadInfoListener(listener: DownloadInfoListener) { eventBus.removeDownloadInfoListener(listener) }
    fun setDownloadListener(listener: DownloadListener?) { eventBus.setDownloadListener(listener) }

    // ── Download lifecycle ────────────────────────────────────

    fun startDownload(archive: Archive, label: String?) {
        repo.assertMainThread()
        when (val staged = stageDownload(archive, label)) {
            is StagedStart.Restarted -> {
                val existing = staged.info
                repo.persistInfo(existing)
                scheduler.ensureDownload()
            }
            is StagedStart.Added -> {
                repo.persistInfo(staged.info)
                scheduler.ensureDownload()
            }
            null -> Unit
        }
    }

    /**
     * Batch form of [startDownload] for "download selected": the in-memory
     * lists change once per archive as before, but the rows are written in
     * ONE transaction (so Room re-emits the downloads once)
     * and the scheduler is kicked once. 300 archives used to mean ~600
     * single-row writes, each re-running the downloads observer (audit C17).
     */
    fun startDownloads(archives: List<Archive>, label: String?) {
        repo.assertMainThread()
        val changed = ArrayList<DownloadInfo>(archives.size)
        for (archive in archives) {
            when (val staged = stageDownload(archive, label)) {
                is StagedStart.Restarted -> changed.add(staged.info)
                is StagedStart.Added -> changed.add(staged.info)
                null -> Unit
            }
        }
        if (changed.isEmpty()) return
        repo.persistInfoBatch(changed)
        scheduler.ensureDownload()
    }

    private sealed class StagedStart {
        class Restarted(val info: DownloadInfo) : StagedStart()
        class Added(val info: DownloadInfo, val list: List<DownloadInfo>) : StagedStart()
    }

    /**
     * In-memory half of starting [archive]: re-queues an existing row or
     * inserts a new one into the lists and the wait list. Persisting,
     * listeners and the scheduler kick are the caller's. Null = nothing to do.
     */
    private fun stageDownload(archive: Archive, label: String?): StagedStart? {
        // Restarting a download clears any stale "paused/timed out" resume-banner entry,
        // otherwise the next foreground would show a ghost banner for an active download.
        DownloadResumeBanner.markResumed(archive.arcid)
        if (scheduler.activeTasks.any { it.arcid == archive.arcid }) return null
        // Enforces the composite-key download invariant ("<=1 download row per
        // arcid"): an arcid already present is re-used, never re-added under a
        // second profile. arcid is a content hash, so a mirror copy on another
        // profile shares the same single local download row + on-disk dir.
        val existing = repo.getDownloadInfo(archive.arcid)
        if (existing != null) {
            // Legacy imported-archive rows (content:// URIs, feature removed
            // 2026-08-05 — audit #69) cannot be re-downloaded. The boot-time
            // cleanup removes such rows, but guard the narrow window where an
            // old row still exists in this session.
            val uri = existing.archiveUri
            if ((uri != null && uri.startsWith("content://")) || existing.state == DownloadState.WAIT) return null
            existing.transition(DownloadState.WAIT)
            scheduler.waitList.add(existing)
            return StagedStart.Restarted(existing)
        }
        val info = archive.toDownloadInfoView().apply {
            this.label = label
            state = DownloadState.WAIT
            time = repo.nextDownloadTime()
            downloadRootUri = DownloadSettings.getCurrentDownloadRootUri()
        }
        val list = repo.getInfoListForLabel(info.label)
        if (list == null) {
            Log.e(TAG, "Can't find download info list with label: $label")
            return null
        }
        list.add(0, info)
        repo.allInfoList.add(0, info)
        repo.allInfoMap[archive.arcid] = info
        scheduler.waitList.add(info)
        // No history row here: starting a download is not reading. History
        // is written by reader sessions only (audit 2026-10-04 C03).
        return StagedStart.Added(info, list)
    }

    fun startRangeDownload(arcidList: List<String>) {
        repo.assertMainThread()
        val changed = ArrayList<DownloadInfo>()
        val ordered = if (DownloadSettings.getDownloadOrder()) arcidList else arcidList.reversed()
        for (arcid in ordered) {
            val info = repo.allInfoMap[arcid]
            if (info != null && info.state in RESTARTABLE_STATES) {
                info.transition(DownloadState.WAIT)
                scheduler.waitList.add(info)
                changed.add(info)
            }
        }
        if (changed.isEmpty()) return
        // One banner write and one transaction for the whole range instead of one per row.
        DownloadResumeBanner.markResumed(changed.map { it.arcid })
        repo.persistInfoBatch(changed)
        scheduler.ensureDownload()
    }

    fun startAllDownload() {
        repo.assertMainThread()
        var update = false
        val changed = ArrayList<DownloadInfo>()
        val downloadOrder = DownloadSettings.getDownloadOrder()
        for (info in repo.allInfoList) {
            if (info.state == DownloadState.NONE || info.state == DownloadState.FAILED) {
                update = true; info.transition(DownloadState.WAIT)
                if (downloadOrder) scheduler.waitList.add(info) else scheduler.waitList.add(0, info)
                changed.add(info)
            }
        }
        DownloadResumeBanner.markResumed(changed.map { it.arcid })
        if (changed.isNotEmpty()) repo.persistInfoBatch(changed)
        if (update) scheduler.ensureDownload()
    }

    fun addDownload(archive: Archive, label: String?, state: DownloadState) {
        repo.assertMainThread()
        repo.addSingleDownload(archive, label, state)
    }

    fun addDownload(archive: Archive, label: String?) { addDownload(archive, label, DownloadState.NONE) }

    // ── Tank download grouping (Track 2) ──────────────────────

    /**
     * Persist a downloaded-tank group (Track 2): group row + tags on every
     * member's download row, asynchronously — the downloads list re-groups
     * on the next Room emission. The member ENQUEUEING itself stays on the
     * regular DownloadService intent path (the caller drives it, mirroring
     * CommonOperations.startDownload), so worker / notification / resume
     * behavior is byte-identical to ordinary downloads. Tagging a member
     * whose row doesn't exist yet is a no-op UPDATE; the caller re-tags
     * after enqueueing so late rows pick the tag up.
     */
    fun tagTankDownloadGroup(
        tankId: String,
        tankName: String,
        serverProfileId: Long,
        memberIdsInOrder: List<String>,
    ) {
        launchTankGroupWrite("Failed to persist tank group $tankId") {
            ServiceRegistry.dataModule.downloadDbRepository.putTankGroup(
                tankId, serverProfileId, tankName, memberIdsInOrder
            )
        }
    }

    /** Untag every member and drop the group row (files/rows untouched). */
    fun dissolveTankGroupAsync(tankId: String, profileId: Long) {
        launchTankGroupWrite("Failed to dissolve tank group $tankId") {
            ServiceRegistry.dataModule.downloadDbRepository.dissolveTankGroup(tankId, profileId)
        }
    }

    /** Remove one member from its downloaded-tank group (member removed app-side). */
    fun untagTankMemberAsync(tankId: String, arcid: String, profileId: Long) {
        launchTankGroupWrite("Failed to untag tank member $arcid") {
            ServiceRegistry.dataModule.downloadDbRepository.removeTankGroupMember(tankId, arcid, profileId)
        }
    }

    /**
     * Runs one downloaded-tank group write (each is a single Room
     * transaction). A failure is logged and surfaced as a Snackbar (audit
     * 2026-10-04 REL-24): no reconciler repairs a group that was never
     * written, and a dissolve that failed leaves the card for the user to
     * delete again. Untag failures are also repaired by the next tank
     * membership sync ([TankMembershipSync]).
     */
    private fun launchTankGroupWrite(failure: String, write: suspend () -> Unit) {
        scope.launch {
            try {
                write()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e(TAG, failure, e)
                postTankGroupWriteFailed()
            }
        }
    }

    private fun postTankGroupWriteFailed() {
        AppEventBus.postTankSyncFailedEvent(
            TankSyncFailedEvent("", "", TankSyncFailedEvent.Kind.DOWNLOAD_GROUP)
        )
    }

    // ── Stop / Delete ─────────────────────────────────────────

    fun stopDownload(arcid: String) {
        repo.assertMainThread()
        scheduler.stopDownload(arcid) ?: return
        scheduler.ensureDownload()
    }

    fun stopCurrentDownload() {
        repo.assertMainThread()
        scheduler.stopCurrentDownload() ?: return
        scheduler.ensureDownload()
    }

    fun stopRangeDownload(arcidList: List<String>) {
        repo.assertMainThread()
        scheduler.stopRangeDownload(arcidList)
        scheduler.ensureDownload()
    }

    fun stopAllDownload() {
        repo.assertMainThread()
        scheduler.stopAllDownload()
    }

    /**
     * Android 15 dataSync FGS time budget exhausted (Service.onTimeout):
     * stop everything in flight or queued — stopping (not failing) keeps the
     * rows restartable — and flag each for [DownloadResumeBanner] so the next
     * foreground shows the "downloads timed out — retry" snackbar with a
     * one-tap re-queue.
     */
    fun pauseAllForSystemBudget() = pauseAllActive(DownloadResumeBanner.Reason.TIMED_OUT)

    /**
     * The system refused the foreground service (Android 12+ background-start
     * limits, an OEM block): downloads would stall unprotected, so pause them
     * resumably and offer them back as "system limit" (audit 2026-10-04 C34 / STAB-14).
     */
    fun pauseAllForSystemLimit() = pauseAllActive(DownloadResumeBanner.Reason.SYSTEM_LIMITED)

    private fun pauseAllActive(reason: DownloadResumeBanner.Reason) {
        repo.assertMainThread()
        val affected = repo.allInfoList.filter {
            it.state == DownloadState.WAIT || it.state == DownloadState.DOWNLOAD
        }
        // Stop first, then mark: stopping a running task clears its banner
        // flag (DownloadScheduler.stopCurrentDownload), which would undo a
        // mark made beforehand for exactly the downloads that were running.
        stopAllDownload()
        for (di in affected) DownloadResumeBanner.mark(di.arcid, reason)
    }

    fun deleteDownload(arcid: String) {
        repo.assertMainThread()
        scheduler.stopDownload(arcid)
        // scheduler.stopDownload only clears the resume banner for active/waiting
        // tasks; a timed-out (FAILED) download is neither, so clear it here too.
        DownloadResumeBanner.markResumed(arcid)
        repo.deleteInfo(arcid) ?: return
        scheduler.ensureDownload()
    }

    /**
     * The delete dialog's delete: removes [arcid]'s row like [deleteDownload]
     * and, when [deleteFiles] is set, its on-disk directory too.
     * [deleteFiles] is remembered as the next delete dialog's default.
     *
     * The row's download root is captured BEFORE the row goes: afterwards
     * resolution falls back to the current download location, which may
     * hold a different archive under the same name. The files are removed
     * on the manager's process scope, so the delete finishes even if the
     * screen that asked for it closes.
     */
    fun deleteDownloadAndFiles(arcid: String, deleteFiles: Boolean) {
        repo.assertMainThread()
        val rootUri = getDownloadInfo(arcid)?.downloadRootUri
        deleteDownload(arcid)
        rememberAndDeleteDirs(deleteFiles, listOf(arcid to rootUri))
    }

    /**
     * Range form of [deleteDownloadAndFiles] for a multi-selection:
     * [arcidList] rows go as in [deleteRangeDownload] (with the
     * [dissolveTankIds] groups); the directories of [infos] go when
     * [deleteFiles] is set. Each info carries the root it was stored under.
     */
    fun deleteRangeDownloadAndFiles(
        infos: List<DownloadInfo>,
        arcidList: List<String>,
        deleteFiles: Boolean,
        dissolveTankIds: Collection<String> = emptyList(),
        standalone: Set<String> = emptySet(),
    ) {
        repo.assertMainThread()
        val targets = infos.map { it.arcid to it.downloadRootUri }
        if (dissolveTankIds.isEmpty()) {
            deleteRangeDownload(arcidList)
            rememberAndDeleteDirs(deleteFiles, targets)
        } else {
            // Only the committed transaction knows which files are still shared.
            DownloadSettings.putRemoveImageFiles(deleteFiles)
            deleteRangeDownload(arcidList, dissolveTankIds, standalone) { deleted ->
                if (deleteFiles) deleteDirs(targets.filter { it.first in deleted })
            }
        }
    }

    /** Seam for tests: removes one archive's download directory. */
    internal var dirDeleter: suspend (arcid: String, rootUri: String?) -> Unit = { arcid, rootUri ->
        DownloadDirs.deleteGalleryDownloadDir(arcid, rootUri)
    }

    private fun rememberAndDeleteDirs(deleteFiles: Boolean, targets: List<Pair<String, String?>>) {
        DownloadSettings.putRemoveImageFiles(deleteFiles)
        if (deleteFiles) deleteDirs(targets)
    }

    private fun deleteDirs(targets: List<Pair<String, String?>>) {
        scope.launch {
            for ((arcid, rootUri) in targets) {
                try {
                    dirDeleter(arcid, rootUri)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.e(TAG, "Failed to delete download files for $arcid", e)
                }
            }
        }
    }

    /**
     * Applies a drag reorder of the downloads list: [infos] is the list as
     * shown before the move (it may hold Room-decoded copies). The
     * DOWNLOAD_TIME values between [fromPosition] and [toPosition] are
     * rotated ([DownloadOrderRotation]) and set on the shown rows, on the live
     * main-thread instances and, through the ordered write queue, in Room, so
     * a later persist of a live object cannot undo the drag. The caller may
     * reorder its own list right after the call.
     */
    fun moveDownloadOrder(infos: List<DownloadInfo>, fromPosition: Int, toPosition: Int) {
        repo.assertMainThread()
        val times = DownloadOrderRotation.rotatedTimes(infos.map { it.arcid to it.time }, fromPosition, toPosition)
        if (times.isEmpty()) return
        for (row in infos) times[row.arcid]?.let { row.time = it }
        repo.applyDownloadTimes(times)
    }

    /**
     * One-shot boot cleanup for rows created by the removed
     * import-local-archive feature (audit #69, removed 2026-08-05). Legacy
     * imported rows carry a content:// [DownloadInfo.archiveUri]; with the
     * feature gone they can neither be opened nor re-downloaded, so drop
     * them. Returns the number of purged rows. Idempotent.
     */
    fun purgeImportedArchiveRows(): Int {
        repo.assertMainThread()
        val legacy = repo.allInfoList
            .filter { it.archiveUri?.startsWith("content://") == true }
            .map { it.arcid }
        if (legacy.isEmpty()) return 0
        deleteRangeDownload(legacy)
        return legacy.size
    }

    /**
     * Stop and delete [arcidList]. [dissolveTankIds] are downloaded-tank
     * cards deleted with these members: their group rows go in the same
     * transaction as the member rows (audit 2026-10-04 REL-24).
     */
    fun deleteRangeDownload(
        arcidList: List<String>,
        dissolveTankIds: Collection<String> = emptyList(),
        standalone: Set<String> = emptySet(),
        onTankDeleted: (Set<String>) -> Unit = {},
    ) {
        repo.assertMainThread()
        fun remove(ids: List<String>) {
            scheduler.stopRangeDownload(ids)
            repo.deleteInfoRange(ids.toHashSet(), dissolveTankIds, ::postTankGroupWriteFailed, onTankDeleted, standalone)
            DownloadResumeBanner.markResumed(ids)
            scheduler.ensureDownload()
        }
        if (dissolveTankIds.isEmpty()) {
            remove(arcidList)
        } else {
            val cards = dissolveTankIds.toSet()
            val rows = arcidList.associateWith { repo.getDownloadInfo(it) }
            launchTankGroupWrite("Failed to resolve shared downloads") {
                val ids = ServiceRegistry.dataModule.downloadDbRepository.deletableMembers(rows.keys, cards, standalone)
                repo.runOnMainThread {
                    if (ids.all { rows[it] === repo.getDownloadInfo(it) }) remove(ids.toList())
                    else postTankGroupWriteFailed()
                }
            }
        }
    }

    // ── Misc ──────────────────────────────────────────────────

    fun resetAllReadingProgress() {
        repo.assertMainThread()
        val list = ArrayList(repo.allInfoList)
        scope.launch {
            try {
                val historyRepo = ServiceRegistry.dataModule.historyRepository
                val lookupCache = ServiceRegistry.dataModule.profileLookupCache
                val client = ServiceRegistry.networkModule.okHttpClient
                val readingHooks = ServiceRegistry.dataModule.downloadReadingHooks
                for (di in list) {
                    // The reader's actual resume position is reconciled from
                    // the reading_progress SP and the Room archive_json
                    // snapshot (ReadingProgressReconciler), with the server's
                    // own progress/lastreadtime pair feeding both. All three
                    // layers must be reset or the old position resurrects.

                    // 1. Local SP save + in-memory tracker, for the
                    // download's own source profile.
                    readingHooks.clearLocalProgress(di.arcid, di.serverProfileId)

                    // 2. Room snapshot for this download's source profile.
                    try {
                        historyRepo.resetReadingProgress(di.arcid, di.serverProfileId)
                    } catch (e: Exception) {
                        Log.e(TAG, "Can't reset snapshot progress for ${di.arcid}", e)
                    }

                    // 3. Server-side progress (fire-and-forget, per source
                    // profile — the auth interceptor picks the matching key
                    // by host). progress=1 with a fresh server lastreadtime
                    // outranks any stale pair on other devices too.
                    try {
                        val baseUrl = resolveSourceBaseUrl(di.serverProfileId, lookupCache)
                        readingHooks.sendProgressReset(baseUrl, di.arcid) {
                            LRRArchiveApi.updateProgress(client, baseUrl, di.arcid, 1, ServerCapabilityCache.tracksProgress(baseUrl))
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w(TAG, "Server progress reset failed for ${di.arcid} (offline?)", e)
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to reset reading progress", e)
            }
        }
    }

    // ── Label CRUD ────────────────────────────────────────────

    /**
     * Moves the downloads in [list] to [label]. [list] may hold Room-decoded
     * copies (the downloads screen passes those), so each row is resolved to
     * the live main-thread instance by arcid first: `DownloadInfo` has
     * reference equality, and changing a copy would leave the live object
     * under its old label for the next persist to write back.
     */
    fun changeLabel(list: List<DownloadInfo>, label: String?) {
        repo.assertMainThread()
        if (label != null && !repo.containLabel(label)) { Log.e(TAG, "Not exits label: $label"); return }
        val dstList = repo.getInfoListForLabel(label) ?: run { Log.e(TAG, "Can't find label with label: $label"); return }
        val changed = ArrayList<DownloadInfo>()
        for (row in list) {
            val info = repo.getDownloadInfo(row.arcid) ?: continue
            if (info.label == label) continue
            val srcList = repo.getInfoListForLabel(info.label)
            if (srcList == null) { Log.e(TAG, "Can't find label with label: " + info.label); continue }
            srcList.remove(info); info.label = label; DownloadRepository.insertSorted(dstList, info); changed.add(info)
        }
        if (changed.isNotEmpty()) repo.persistInfoBatch(changed)
    }

    fun addLabel(label: String?) {
        repo.assertMainThread()
        if (label == null || repo.containLabel(label)) return
        repo.addLabel(label)
        eventBus.forEachListener { it.onUpdateLabels() }
    }

    fun moveLabel(fromPosition: Int, toPosition: Int) {
        repo.assertMainThread(); repo.moveLabel(fromPosition, toPosition)
        eventBus.forEachListener { it.onUpdateLabels() }
    }

    fun renameLabel(from: String, to: String) {
        repo.assertMainThread()
        repo.renameLabel(from, to) ?: return
        eventBus.forEachListener { it.onRenameLabel(from, to) }
    }

    fun deleteLabel(label: String) {
        repo.assertMainThread()
        repo.deleteLabel(label) ?: return
        eventBus.forEachListener { it.onChange() }
    }

    companion object {
        private val TAG = DownloadManager::class.java.simpleName
        private const val RATING_SYNC_PREFS = "download_rating_sync"

        /** States a range start re-queues. */
        private val RESTARTABLE_STATES = setOf(DownloadState.NONE, DownloadState.FAILED, DownloadState.FINISH)
        const val DOWNLOAD_INFO_HEADER = "gid,token,title,title_jpn,thumb,category,posted,uploader,rating,rated,simple_lang,simple_tags,thumb_width,thumb_height,span_size,span_index,span_group_index,favorite_slot,favorite_name,pages"
    }
}
