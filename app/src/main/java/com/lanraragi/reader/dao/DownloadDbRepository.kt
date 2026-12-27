package com.lanraragi.reader.dao

import androidx.room.withTransaction
import com.lanraragi.reader.domain.Archive
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/**
 * Repository for download-related database operations.
 *
 * Post-L1 the `DOWNLOADS` table is gone — download rows live on
 * `ARCHIVE_LOCAL_STATE` keyed off `DOWNLOAD_STATE IS NOT NULL`. The
 * label and dirname tables are unchanged and continue to flow through
 * [DownloadRoomDao].
 *
 * **Atomicity strategy**: the per-archive download mutations
 * (`putDownloadInfo`, `removeDownloadInfoByArcid`, `updateRating`) use
 * the INSERT-OR-IGNORE-then-UPDATE pattern. Each statement is its own
 * atomic SQL op; the pair preserves cross-subsystem columns
 * (history / favorite) without putting the calling coroutine into
 * Room's transaction dispatcher — that would otherwise deadlock the
 * invalidation observer that drives [observeDownloads] in unit tests
 * with inline executors.
 *
 * The operations that *do* take a `withTransaction` lock are
 * [updateDownloadTimes], so a drag reorder is stored all or nothing (its
 * callers already serialise it through the ordered download write queue),
 * and the tank
 * group writes (group row + per-row tags, audit 2026-10-04 REL-24), so a
 * failure can never leave a group row whose members are untagged or a
 * deleted tank's group row behind. The other batch operations are
 * sequenced loops over the atomic mutations.
 *
 * **Important distinction**: there is also a
 * [com.lanraragi.reader.download.DownloadRepository] that manages
 * IN-MEMORY download collections (lists, labels, infos). This class
 * handles the DATABASE persistence layer. Two separate concerns.
 *
 * Registered as a lazy val in [com.lanraragi.reader.module.DataModule].
 */
class DownloadDbRepository(
    private val archiveLocalStateDao: ArchiveLocalStateDao,
    private val downloadDao: DownloadRoomDao,
    private val database: AppDatabase,
    private val decodeDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    // ═══════════════════════════════════════════════════════════
    // DOWNLOAD INFO
    // ═══════════════════════════════════════════════════════════

    suspend fun getAllDownloadInfo(): List<DownloadInfo> {
        val rows = archiveLocalStateDao.getAllDownloads()
        val list = rows.map { it.toDownloadInfoView() }
        for (info in list) {
            // Reset transient WAIT/DOWNLOAD states (process restart →
            // these aren't real anymore). Mirrors v22 behavior.
            if (info.state == DownloadState.WAIT || info.state == DownloadState.DOWNLOAD) {
                info.state = DownloadState.NONE
            }
        }
        return list
    }

    /**
     * Persist the boot-time reset of transient WAIT/DOWNLOAD rows to NONE so the
     * Room-Flow-driven download list (which reads raw rows) agrees with the in-memory
     * normalization in [getAllDownloadInfo]. Call once at process start only — at
     * runtime those states are real. Returns the arcids that were reset.
     */
    suspend fun resetTransientDownloadStates(): List<String> =
        archiveLocalStateDao.resetTransientDownloadStates()

    /**
     * Returns a [Flow] that emits the current download list whenever
     * the persisted download fields change. The adapter to memory
     * views is applied on each emission.
     *
     * **Profile-agnostic**: returns downloads from every configured
     * profile. Cross-profile UX (badge on `serverProfileId != active`,
     * orphan handling, per-archive resume) treats the list as a global
     * inventory of "what's on disk", with profile membership rendered
     * per-row. Filtering by `getActiveProfileId()` here would race
     * against profile switching — the captured id is stale by the time
     * the user navigates back to the downloads list — and surfaced as
     * the "empty list after switch" symptom.
     */
    fun observeDownloads(): Flow<List<DownloadInfo>> {
        // ARCHIVE_LOCAL_STATE is shared with history/favorites, so a write to
        // any subsystem invalidates this Room query and re-emits — even when
        // the download rows are byte-for-byte identical. Drop those duplicate
        // emissions before the per-row archive_json decode (O(N) JSON parse):
        // ArchiveLocalState is a data class, so distinctUntilChanged compares
        // the projected download rows by value.
        //
        // flowOn keeps the surviving O(N) decode off the collector's
        // dispatcher — DownloadsViewModel collects on viewModelScope (main).
        // CPU-bound parse, hence Default rather than IO.
        return archiveLocalStateDao.observeAllDownloads()
            .distinctUntilChanged()
            .map { rows -> rows.map { it.toDownloadInfoView() } }
            .flowOn(decodeDispatcher)
            .endOnDbFailure(TAG, "downloads")
    }

    /**
     * arcid -> state of every download, re-emitted only when one of them
     * changes (not on history or favourite writes to the shared table, and
     * without decoding the archive JSON).
     */
    fun observeDownloadStates(): Flow<Map<String, DownloadState>> =
        archiveLocalStateDao.observeDownloadStates()
            .map { rows -> rows.associate { it.arcid to it.state } }
            .distinctUntilChanged()
            .endOnDbFailure(TAG, "download states")

    /**
     * Writes new DOWNLOAD_TIME values ([times], arcid to time) for a drag
     * reorder ([com.lanraragi.reader.download.DownloadOrderRotation]). The
     * per-row UPDATEs succeed or fail as a unit, so the persisted order is
     * always consistent.
     */
    suspend fun updateDownloadTimes(times: Map<String, Long>) {
        if (times.isEmpty()) return
        database.withTransaction {
            for ((arcid, time) in times) {
                archiveLocalStateDao.updateDownloadTime(arcid, time)
            }
        }
    }

    suspend fun putDownloadInfo(downloadInfo: DownloadInfo) {
        archiveLocalStateDao.upsertDownloadMerged(downloadInfo, ::buildDownloadUpsertRow)
    }

    /**
     * Resolve the persisted download tree URI for [arcid]. DownloadDirs
     * uses this in [com.lanraragi.reader.download.DownloadDirs.findGalleryDownloadDir]
     * to keep already-downloaded archives reachable after the user
     * changes [com.lanraragi.reader.settings.DownloadSettings.getDownloadLocation].
     * Returns NULL for legacy rows that have not been backfilled yet
     * (caller falls back to the current setting).
     */
    suspend fun getDownloadRootUri(arcid: String): String? =
        archiveLocalStateDao.getDownloadRootUri(arcid)

    /**
     * True when [arcid] is in the download list in any state. Safe to call
     * from IO coroutines (unlike the in-memory `DownloadManager` lookups,
     * which assert the main thread); used by the reader's routing to
     * decide whether a partial or not-yet-started download should open
     * as a hybrid session.
     */
    suspend fun isDownloadTracked(arcid: String): Boolean =
        archiveLocalStateDao.hasDownloadRow(arcid)

    internal suspend fun downloadOwner(arcid: String) = archiveLocalStateDao.getDownloadProfileIdByArcid(arcid)

    /** Fresh persisted state of [arcid]'s download row, null when there is none. */
    suspend fun getDownloadState(arcid: String): DownloadState? =
        archiveLocalStateDao.getDownloadState(arcid)

    /**
     * One-shot UPDATE driven by the boot-time backfill in
     * [com.lanraragi.reader.LRReaderApplication]. Sets DOWNLOAD_ROOT_URI on
     * every download row that still has it as NULL, so legacy rows
     * adopt the current download location as their persistent root
     * before the user can change the setting again.
     */
    suspend fun backfillDownloadRootUri(uri: String) = database.withTransaction {
        downloadDao.invalidateUnrootedSizes()
        archiveLocalStateDao.backfillDownloadRootUri(uri)
    }

    /**
     * Update the rating for a download identified by [arcid]. The
     * rating lives in `archive_json`, so the in-row update has to
     * load, patch, and rewrite the JSON column.
     */
    suspend fun updateRating(arcid: String, rating: Float) {
        archiveLocalStateDao.patchArchiveJsonForDownload(arcid) { json ->
            ArchiveLocalStateJson.decodeFromString(Archive.serializer(), json)
                .copy(rating = rating).toArchiveJson()
        }
    }

    suspend fun removeDownloadInfoByArcid(arcid: String) = database.withTransaction {
        // Resolve the download row's profile before clearing, so its
        // (arcid, profile) row can be collapsed if no subsystem remains.
        val pid = archiveLocalStateDao.getDownloadProfileIdByArcid(arcid) ?: return@withTransaction
        archiveLocalStateDao.clearDownloadAndPruneForProfile(arcid, pid)
        invalidateSize(arcid)
    }

    suspend fun putDownloadInfoBatch(list: List<DownloadInfo>) {
        if (list.isEmpty()) return
        // Merge reads join the batch transaction (upsertDownloadBatchMerged),
        // closing the read-then-write lost-update window the old
        // outside-the-transaction map had.
        archiveLocalStateDao.upsertDownloadBatchMerged(list, ::buildDownloadUpsertRow)
    }

    suspend fun removeDownloadInfoBatchByArcids(arcids: List<String>) = database.withTransaction {
        if (arcids.isEmpty()) return@withTransaction
        archiveLocalStateDao.clearDownloadAndPruneBatch(arcids)
        for (id in arcids) invalidateSize(id)
    }

    /**
     * Compute the row values for the idempotent INSERT-OR-IGNORE-then-
     * UPDATE download upsert. INSERT seeds a new row only if absent;
     * UPDATE writes the download columns regardless. Cross-subsystem
     * columns (history / favorite) on a pre-existing row stay untouched.
     */
    private suspend fun buildDownloadUpsertRow(
        downloadInfo: DownloadInfo,
        existing: ArchiveLocalState?,
    ): DownloadUpsertRow {
        // Merge into any existing archive_json instead of overwriting it with the lossy
        // DownloadInfo.toArchive() (which zeroes pagecount/progress/summary). The row is
        // shared with history/favorites and pagecount<=0 makes
        // GalleryOpenHelper treat a partial download as "complete" — wholesale rewriting
        // it on every state transition is what regressed truncated local reads. Overlay
        // only the display fields the DownloadInfo actually owns. [existing] is
        // supplied by the DAO's merged-upsert wrapper so the read shares the
        // write's transaction (lost-update fix).
        if (downloadInfo.state != DownloadState.FINISH || existing?.downloadState != DownloadState.FINISH ||
            existing.downloadRootUri != downloadInfo.downloadRootUri
        ) invalidateSize(downloadInfo.arcid)
        val archiveJson = if (existing != null) {
            // Keep the stored value when the in-memory DownloadInfo has no
            // better one: a corrupt-json boot fallback or a legacy import
            // carries a blank title/thumb, and overlaying "" here would blank
            // the good values a later history/detail write already repaired.
            val existingArchive = existing.toArchive()
            existingArchive.copy(
                title = downloadInfo.title?.takeUnless { it.isBlank() } ?: existingArchive.title,
                thumbnailUrl = downloadInfo.thumb?.takeUnless { it.isBlank() } ?: existingArchive.thumbnailUrl,
                rating = downloadInfo.rating,
                serverProfileId = downloadInfo.serverProfileId,
                // A known page count (server metadata / worker page list)
                // wins; an unknown one never erases a stored value.
                pagecount = if (downloadInfo.pagecount > 0) downloadInfo.pagecount else existingArchive.pagecount,
            ).toArchiveJson()
        } else {
            downloadInfo.toArchive().toArchiveJson()
        }
        return DownloadUpsertRow(
            arcid = downloadInfo.arcid,
            serverProfileId = downloadInfo.serverProfileId,
            archiveJson = archiveJson,
            downloadState = downloadInfo.state,
            downloadLegacy = downloadInfo.legacy,
            downloadTime = downloadInfo.time,
            downloadLabel = downloadInfo.label,
            downloadArchiveUri = downloadInfo.archiveUri,
            downloadRootUri = downloadInfo.downloadRootUri,
            downloadFailureReason = downloadInfo.failureReason,
        )
    }

    // ═══════════════════════════════════════════════════════════
    // TANK DOWNLOAD GROUPS (Track 2)
    // ═══════════════════════════════════════════════════════════

    private val tankGroupDao: TankDownloadGroupDao get() = database.tankDownloadGroupDao()

    /** Downloads-list card source: every downloaded-tank group, newest first. */
    fun observeTankGroups(): Flow<List<TankDownloadGroup>> =
        tankGroupDao.observeAll().endOnDbFailure(TAG, "tank groups")

    internal suspend fun downloadRowsForMembers(ids: Collection<String>) =
        ids.chunked(SQL_IN_CHUNK).flatMap { archiveLocalStateDao.getDownloadsByArcids(it) }

    suspend fun getTankGroup(tankId: String, profileId: Long): TankDownloadGroup? = tankGroupDao.getById(tankId, profileId)

    // ── Tank membership ───────────────────────────────────────────
    // The group row's member id list is the truth. DOWNLOAD_TANK_ID on a
    // member's download row is an index derived from it: written only by
    // [retag], inside the same transaction as the group row it follows,
    // and re-derived from every group row once per boot ([rebuildTankTags]).
    // An arcid in two tanks' lists is tagged with the newest group, the
    // card it folds into (TankDownloadGrouping).

    /**
     * Make the tags of [tankId]'s rows follow [memberIds] (null: the group
     * is gone). [take] = the group is the newest one, so it also takes
     * members another tank tags (a new download); otherwise those keep their
     * tag. Inside a transaction only.
     */
    private suspend fun retag(tankId: String, memberIds: List<String>?, take: Boolean = false) {
        archiveLocalStateDao.clearDownloadTankId(tankId)
        // The legacy tag has no profile. Preserve claims on other profiles too.
        val taken = if (take) memberIds.orEmpty().toHashSet() else emptySet()
        for (group in tankGroupDao.matching(tankId)) {
            for (id in TankGroupReconciler.decode(group.memberIdsJson)) {
                if (id in taken) archiveLocalStateDao.setDownloadTankId(id, tankId)
                else archiveLocalStateDao.setDownloadTankIdIfFree(id, tankId)
            }
        }
    }

    /**
     * Re-derive every DOWNLOAD_TANK_ID from the group rows (boot, before the
     * download list is read), writing only the rows whose tag differs. Repairs
     * tags a crash or an older version left out of step, and tags members
     * whose download row was created after the group was written.
     */
    suspend fun rebuildTankTags() = database.withTransaction {
        val expected = HashMap<String, String>()
        for (group in tankGroupDao.getAll().sortedWith(TankDownloadGroup.NEWEST_FIRST)) {
            for (arcid in TankGroupReconciler.decode(group.memberIdsJson)) expected.putIfAbsent(arcid, group.tankId)
        }
        for (row in archiveLocalStateDao.getDownloadTankIds()) {
            val tag = expected[row.arcid]
            if (tag != row.tankId) archiveLocalStateDao.setDownloadTankId(row.arcid, tag)
        }
    }

    /**
     * Create/refresh the group row for a downloaded tank and tag every
     * member's download row. [memberIdsInOrder] is the tank order at
     * download time (drives the offline session rebuild).
     */
    suspend fun putTankGroup(
        tankId: String,
        serverProfileId: Long,
        name: String,
        memberIdsInOrder: List<String>,
    ) = database.withTransaction {
        val existing = tankGroupDao.getById(tankId, serverProfileId)
        if (existing != null && serverProfileId == 0L) return@withTransaction
        tankGroupDao.upsert(
            TankDownloadGroup(
                tankId = tankId,
                serverProfileId = serverProfileId,
                name = name,
                memberIdsJson = ArchiveLocalStateJson.encodeToString(
                    ListSerializer(String.serializer()), memberIdsInOrder
                ),
                createdTime = existing?.createdTime ?: System.currentTimeMillis(),
            )
        )
        retag(tankId, memberIdsInOrder, take = existing == null)
    }

    /**
     * Bring a downloaded tank group in line with the server's CURRENT
     * membership (spec 2026-09-21 §1): rewrite ids/order/name via
     * [TankGroupReconciler], then re-derive the per-row tags (removed
     * members are untagged; their download rows survive as standalone
     * downloads). Returns null when there is no such group, the
     * group belongs to another profile, or nothing changed.
     */
    suspend fun reconcileTankGroup(
        tankId: String,
        serverName: String,
        serverMemberIds: List<String>,
        activeProfileId: Long,
    ): TankGroupReconciler.Result? = database.withTransaction {
        if (activeProfileId == 0L) return@withTransaction null
        var result: TankGroupReconciler.Result? = null
        tankGroupDao.modify(tankId, activeProfileId) { group ->
            val r = TankGroupReconciler.reconcile(group, serverName, serverMemberIds, activeProfileId)
            result = r
            r?.group ?: group
        }
        result?.also { retag(tankId, TankGroupReconciler.decode(it.group.memberIdsJson)) }
    }

    /**
     * The downloaded tank group, on ANY profile, whose MEMBER ID LIST claims
     * [arcid], or null (spec 2026-09-21 §6: members of a downloaded tank
     * cannot be deleted one by one). Group-row truth, not the per-row tag.
     * Profile-independent because the download row is one per arcid and
     * shared by mirrors on other profiles (#104).
     */
    suspend fun findTankGroupClaiming(arcid: String): TankDownloadGroup? =
        tankGroupDao.getAll().firstOrNull { group ->
            arcid in TankGroupReconciler.decode(group.memberIdsJson)
        }

    /** Ordered member ids stored on the group row (empty when the row is gone). */
    suspend fun getTankGroupMemberIds(tankId: String, profileId: Long): List<String> {
        val group = tankGroupDao.getById(tankId, profileId) ?: return emptyList()
        return runCatching {
            ArchiveLocalStateJson.decodeFromString(
                ListSerializer(String.serializer()), group.memberIdsJson
            )
        }.getOrDefault(emptyList())
    }

    /**
     * Member archive snapshots for a tank group in STORED TANK ORDER
     * (pagecounts ride archive_json — the offline whole-tank session
     * seed is built from these). Membership truth is the GROUP ROW's id
     * list, not the per-row tag: a member enqueued after the group was
     * persisted is still found the moment its download row exists.
     */
    suspend fun getTankMemberArchives(tankId: String, profileId: Long): List<Archive> {
        val order = getTankGroupMemberIds(tankId, profileId)
        if (order.isEmpty()) return emptyList()
        // Chunked (audit 2026-10-06 N10): SQLite before Android 12 binds at
        // most 999 variables, and a tank can hold more members. One
        // transaction keeps the chunks a single consistent read.
        val rows = database.withTransaction {
            order.distinct().chunked(SQL_IN_CHUNK).flatMap { archiveLocalStateDao.getDownloadsByArcids(it) }
        }
        val byId = rows.associate { it.arcid to it.toArchive().copy(serverProfileId = it.serverProfileId) }
        return order.mapNotNull { byId[it] }
    }

    /**
     * Remove ONE member from a tank group (member removed from the tank
     * app-side): rewrite the group's id list and clear the row tag; the
     * member reappears as a standalone download.
     */
    suspend fun removeTankGroupMember(tankId: String, arcid: String, profileId: Long): Unit = database.withTransaction {
        if (profileId == 0L) return@withTransaction
        var remaining: List<String>? = null
        tankGroupDao.modify(tankId, profileId) { group ->
            val rest = TankGroupReconciler.decode(group.memberIdsJson).filterNot { it == arcid }
            if (rest.isEmpty()) {
                null
            } else {
                remaining = rest
                group.copy(
                    memberIdsJson = ArchiveLocalStateJson.encodeToString(
                        ListSerializer(String.serializer()), rest
                    )
                )
            }
        }
        retag(tankId, remaining)
    }

    /**
     * Dissolve a tank group: drop the group row and untag every member —
     * the members reappear as standalone downloads (files untouched).
     */
    suspend fun dissolveTankGroup(tankId: String, profileId: Long) = database.withTransaction {
        if (profileId == 0L) return@withTransaction
        tankGroupDao.delete(tankId, profileId)
        retag(tankId, null)
    }

    /** Shared members stay in the scheduler and on disk. Recheck inside the delete transaction. */
    internal suspend fun deletableMembers(
        arcids: Set<String>, selected: Set<String>, standalone: Set<String> = emptySet(),
    ): Set<String> {
        val groups = tankGroupDao.getAll()
        check(groups.count { it.cardKey in selected && it.serverProfileId > 0 } == selected.size)
        val protected = mutableSetOf<String>()
        val owned = mutableSetOf<String>()
        val owners = arcids.chunked(SQL_IN_CHUNK).flatMap { archiveLocalStateDao.getDownloadsByArcids(it) }
            .associate { it.arcid to it.serverProfileId }
        for (group in groups) {
            for (id in TankGroupReconciler.decode(group.memberIdsJson)) {
                if (group.cardKey !in selected) protected.add(id)
                else if (owners[id] == group.serverProfileId) owned.add(id)
            }
        }
        return arcids.filterTo(mutableSetOf()) { it in standalone || (it in owned && it !in protected) }
    }

    suspend fun removeDownloadsAndDissolveTankGroups(
        arcids: List<String>, tankIds: Collection<String>, standalone: Set<String> = emptySet(),
    ) =
        database.withTransaction {
            val selected = tankIds.toHashSet()
            val deletable = deletableMembers(arcids.toSet(), selected, standalone)
            val removed = tankGroupDao.getAll().filter { it.cardKey in selected }
            removeDownloadInfoBatchByArcids(deletable.toList())
            for (group in removed) {
                tankGroupDao.delete(group.tankId, group.serverProfileId)
                retag(group.tankId, null)
            }
            deletable.toSet()
        }

    // ═══════════════════════════════════════════════════════════
    // DOWNLOAD DIRNAME (separate table, not touched by L1)
    // ═══════════════════════════════════════════════════════════

    internal suspend fun sizePointer(id: String, owner: Long, root: String?, finished: Boolean) =
        downloadDao.sizePointer(id, owner, root, finished)

    internal suspend fun sizePointer(id: String): DownloadDirname? = downloadDao.loadDirname(id)

    /** Caller holds the measurement mutex. Keep the generation for resuming a partial repair. */
    internal suspend fun prepareRepair(id: String, generation: Long) = downloadDao.prepareRepair(id, generation) == 1

    internal suspend fun invalidateSize(id: String) = downloadDao.invalidateSize(id)

    internal suspend fun publishSize(pointer: DownloadDirname, owner: Long, root: String?): Boolean =
        downloadDao.publishSize(
            pointer.arcid, owner, root, pointer.generation,
            requireNotNull(pointer.measuredPath), requireNotNull(pointer.modified), requireNotNull(pointer.bytes),
        ) == 1

    suspend fun getDownloadDirname(arcid: String): String? {
        return downloadDao.loadDirname(arcid)?.dirname
    }

    suspend fun putDownloadDirname(arcid: String, dirname: String) {
        val raw = downloadDao.loadDirname(arcid)
        if (raw != null) {
            raw.dirname = dirname
            raw.bytes = null
            raw.generation = kotlin.random.Random.nextLong()
            downloadDao.updateDirname(raw)
        } else {
            val newRaw = DownloadDirname(arcid = arcid, dirname = dirname)
            downloadDao.insertDirname(newRaw)
        }
    }

    /** Every stored `arcid → dirname` pointer. */
    suspend fun getAllDownloadDirnamePointers(): Map<String, String> =
        downloadDao.loadAllDirnames().mapNotNull { row -> row.dirname?.let { row.arcid to it } }.toMap()

    /** One cross-profile snapshot, without loading archive JSON or decoding tags. */
    internal suspend fun downloadOwnership() = database.withTransaction {
        archiveLocalStateDao.downloadIds().toHashSet() to getAllDownloadDirnamePointers()
    }

    /** Every stored dirname, for allocating a name no other arcid claims. */
    suspend fun getAllDownloadDirnames(): List<String> = downloadDao.loadAllDirnameValues()

    suspend fun removeDownloadDirname(arcid: String) {
        downloadDao.deleteDirnameByKey(arcid)
    }

    // ═══════════════════════════════════════════════════════════
    // DOWNLOAD LABELS (separate table, not touched by L1)
    // ═══════════════════════════════════════════════════════════

    suspend fun getAllDownloadLabels(): List<DownloadLabel> {
        return downloadDao.getAllDownloadLabels()
    }

    suspend fun addDownloadLabel(label: String): DownloadLabel {
        val existing = downloadDao.findLabelByName(label)
        if (existing != null) return existing
        val raw = DownloadLabel()
        raw.label = label
        raw.time = System.currentTimeMillis()
        raw.id = downloadDao.insertLabel(raw)
        return raw
    }

    /**
     * Batch-insert multiple orphan label strings. Returns the list of
     * [DownloadLabel] entities with their assigned IDs.
     */
    suspend fun addDownloadLabels(labels: List<String>): List<DownloadLabel> {
        if (labels.isEmpty()) return emptyList()
        val now = System.currentTimeMillis()
        val entities = labels.mapIndexed { index, label ->
            DownloadLabel().apply {
                this.label = label
                this.time = now + index
            }
        }
        val ids = downloadDao.insertLabels(entities)
        for (i in entities.indices) {
            entities[i].id = ids[i]
        }
        return entities
    }

    suspend fun addDownloadLabel(raw: DownloadLabel): DownloadLabel {
        raw.id = null
        raw.id = downloadDao.insertLabel(raw)
        return raw
    }

    /**
     * Renames one label and leaves its TIME alone: the caller's copy of the
     * row can hold a time from before a reorder, and writing that back
     * would undo the reorder.
     */
    suspend fun renameDownloadLabel(id: Long, label: String) {
        downloadDao.renameLabel(id, label)
    }

    /**
     * Moves the label at [fromPosition] of the label list to [toPosition].
     * TIME is the order column: the labels' TIME values are handed out
     * again in the new order, each raised just enough to come after the one
     * before it. Labels with distinct times keep the same set of values;
     * labels that shared a time (made in the same millisecond, where a
     * rotation of equal values changed nothing) get distinct ones. All in
     * one transaction.
     */
    suspend fun moveDownloadLabel(fromPosition: Int, toPosition: Int) {
        if (fromPosition == toPosition) return
        database.withTransaction {
            val labels = downloadDao.getAllDownloadLabels().toMutableList()
            if (fromPosition !in labels.indices || toPosition !in labels.indices) return@withTransaction
            val times = labels.map { it.time }
            labels.add(toPosition, labels.removeAt(fromPosition))
            var previous = Long.MIN_VALUE
            val changed = ArrayList<DownloadLabel>()
            for ((i, label) in labels.withIndex()) {
                val time = if (i == 0) times[0] else maxOf(times[i], previous + 1)
                previous = time
                if (label.time != time) {
                    label.time = time
                    changed.add(label)
                }
            }
            if (changed.isNotEmpty()) downloadDao.updateLabels(changed)
        }
    }

    suspend fun removeDownloadLabel(raw: DownloadLabel) {
        downloadDao.deleteLabel(raw)
    }

    private companion object {
        /** Ids per `IN (...)` query, under the 999 bind-variable cap of older SQLite. */
        const val SQL_IN_CHUNK = 500

        const val TAG = "DownloadDbRepository"
    }
}
