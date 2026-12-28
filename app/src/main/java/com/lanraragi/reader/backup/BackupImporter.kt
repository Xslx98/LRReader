package com.lanraragi.reader.backup

import android.content.SharedPreferences
import android.util.Log
import androidx.core.content.edit
import androidx.room.withTransaction
import com.lanraragi.reader.backup.BackupMerge.Relink
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.server.LRRSecureStorageUnavailableException
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DailyReadingAggregate
import com.lanraragi.reader.dao.DownloadDirname
import com.lanraragi.reader.dao.DownloadLabel
import com.lanraragi.reader.dao.QuickSearch
import com.lanraragi.reader.dao.SearchHistoryEntry
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.dao.TankDownloadGroup
import com.lanraragi.reader.reading.LocalReadingProgress

/**
 * Merges a backup into this device's data (audit C05, ruling R18). Only explicit v2
 * deletion records supersede newer-feature data; see [BackupMerge] for the per-field rules. Database writes are one
 * transaction; the two preference files are written after it commits, and a
 * failure there is a [CommittedRestoreException]. Restored
 * profiles have no API key and are never made active: the user picks a server
 * and enters its key as usual.
 *
 * @param currentRootUri the download root in use now, searched for re-linkable downloads
 * @param markKeyless records "no key yet" for a restored profile, as adding a
 *   server without a key does; without it the boot check
 *   [ServerSession.markReauthIfProfilesUnprotected] takes the restored profile
 *   for a lost key and asks for reauthentication on every launch
 */
class BackupImporter(
    private val db: AppDatabase,
    private val settings: SharedPreferences,
    private val readingProgress: SharedPreferences,
    private val relinker: DownloadRelinker,
    private val currentRootUri: () -> String?,
    private val markKeyless: (Long) -> Unit = { ServerSession.setApiKeyForProfile(it, null) },
) {

    data class Result(
        val profilesAdded: Int = 0,
        val archivesRestored: Int = 0,
        val downloadsRelinked: Int = 0,
        val downloadsSkipped: Int = 0,
        val settingsApplied: Int = 0,
    )

    /**
     * The database part of a restore is committed and a later step failed:
     * [result] is on the device, so the app must reload as after a restore.
     */
    class CommittedRestoreException(val result: Result, cause: Throwable) :
        Exception("Restore failed after its database commit", cause)

    suspend fun restore(backup: LrrBackup): Result =
        com.lanraragi.reader.download.DownloadDirs.withStableOwnership { restoreLocked(backup) }

    private suspend fun restoreBookFields(fields: List<BackupBookField>, profiles: Map<Long, Long>) {
        val dao = db.miscDao()
        val local = dao.allBookFields().associateBy {
            com.lanraragi.reader.dao.BookKey(it.profile, it.tank, it.book) to it.field
        }.toMutableMap()
        val changes = fields.mapNotNull { row ->
            val profile = requireNotNull(profiles[row.profile])
            val incoming = com.lanraragi.reader.dao.BookField(profile, row.tank, row.book, row.field, row.value, row.edited)
            incoming.validate()
            val key = com.lanraragi.reader.dao.BookKey(profile, row.tank, row.book) to row.field
            val old = local[key]
            val selected = when {
                row.field == "comic_mute" && old?.value == 1 -> null
                row.field == "comic_mute" && incoming.value == 1 && old != null ->
                    com.lanraragi.reader.dao.BookField(profile, row.tank, row.book, row.field, 1, maxOf(old.edited, incoming.edited))
                incoming.supersedes(old) -> incoming
                else -> null
            }
            selected?.also { local[key] = it }
        }
        dao.putBookFields(changes)
    }

    private suspend fun restoreLocked(backup: LrrBackup): Result {
        DirectionBackup.validate(backup)
        DirectionBackup.finish(db, settings)
        // Disk scan first, outside the transaction.
        val roots = listOfNotNull(currentRootUri()) + backup.archives.mapNotNull { it.downloadRootUri }
        val onDisk = relinker.index(roots)
        val reusable = verifiedCopies(backup, onDisk)
        val relinkedIds = mutableMapOf<String, Long>()
        val (result, ids, addedIds) = db.withTransaction {
            val (profileIds, addedIds) = restoreProfiles(backup.profiles)
            DirectionBackup.stage(db, backup, profileIds)
            val ids = withLegacyRows(profileIds, backup.profiles)
            val archives = restoreArchives(backup.archives, ids, onDisk, relinkedIds)
            if (backup.version >= 2 && backup.bookFields.isNotEmpty()) restoreBookFields(backup.bookFields, profileIds)
            if (backup.version >= 2) {
                for ((id, shelf) in backup.shelves) restoreShelf(db, id, requireNotNull(profileIds[id]), shelf)
            }
            restoreLabels(backup.downloadLabels)
            restoreTankGroups(backup.tankGroups, ids, reusable.localOwners(ids))
            restoreQuickSearches(backup.quickSearches)
            restoreSearchHistory(backup.searchHistory, ids)
            restoreAggregates(backup.dailyAggregates, ids)
            // Last inside the transaction: a restored profile never exists
            // without its "no key yet" entry, or a process death right after
            // the commit made the boot check ask for keys that were never
            // there. A rolled-back restore leaves only entries for ids no row
            // has (the next profile with such an id writes its own key).
            markProfilesKeyless(addedIds)
            Triple(archives.copy(profilesAdded = addedIds.size), ids, addedIds)
        }
        if (backup.version >= 2) for (shelf in backup.shelves.values) {
            com.lanraragi.reader.dao.ShelfStore.eventTime(
                maxOf(shelf.books.maxOfOrNull { it.activity } ?: 0L, shelf.hides.values.maxOrNull() ?: 0L),
            )
        }
        // Entries from backups made before progress was kept per server belong to its active one.
        val legacyOwner = backup.profiles.firstOrNull { it.isActive }?.id?.let { ids[it] }
        return try {
            remapMarkers(backup, ids, onDisk, relinkedIds)
            mergeReadingProgress(backup.readingProgress, ids, legacyOwner)
            val count = BackupSettings.apply(settings, backup.settings)
            result.copy(settingsApplied = count + DirectionBackup.finish(db, settings))
        } catch (@Suppress("TooGenericExceptionCaught") e: Throwable) {
            // Even cancellation during pending preference replay cannot undo the database commit.
            // Report the committed state so the restore UI reloads rather than claiming nothing changed.
            throw CommittedRestoreException(result, e)
        }
    }

    private fun remapMarkers(
        backup: LrrBackup, ids: Map<Long, Long>, onDisk: Map<String, Relink>, relinked: Map<String, Long>,
    ) {
        for (row in backup.archives) {
            val owner = ids[row.profileId] ?: continue
            if (owner != row.profileId && relinked[row.arcid] == owner &&
                row.downloadState == com.lanraragi.reader.dao.DownloadState.FINISH.code
            ) relinker.remapVerified(onDisk.getValue(row.arcid), row.arcid, row.profileId, owner)
        }
    }

    /** @return backup profile id → local id, and the local ids of the added profiles */
    private suspend fun restoreProfiles(profiles: List<BackupProfile>): Pair<Map<Long, Long>, List<Long>> {
        val misc = db.miscDao()
        val ids = HashMap(BackupMerge.matchProfiles(misc.getAllServerProfiles(), profiles))
        val missing = profiles.filter { it.id !in ids }
        val added = ArrayList<Long>(missing.size)
        for (p in missing) {
            val id = misc.insertServerProfile(
                ServerProfile(
                    name = p.name, url = p.url, isActive = false,
                    allowCleartext = BackupMerge.restoredAllowCleartext(p),
                )
            )
            ids[p.id] = id
            added += id
        }
        return ids to added
    }

    /**
     * Rows from before multi-server support carry profile id 0, which the source
     * device resolves to its active server ([com.lanraragi.reader.server.resolveSourceBaseUrl]).
     * No backup profile has that id, so without this mapping they were dropped
     * (audit 2026-10-06f REL-01). They go to the backup's active server; with no
     * active server they stay legacy rows.
     */
    private fun withLegacyRows(ids: Map<Long, Long>, profiles: List<BackupProfile>): Map<Long, Long> {
        val legacyOwner = profiles.firstOrNull { it.isActive }?.id?.let { ids[it] }
        return ids + (LEGACY_PROFILE_ID to (legacyOwner ?: LEGACY_PROFILE_ID))
    }

    /**
     * With the secure store down every key is unreadable anyway and the boot
     * check rightly asks for reauthentication, so the restore still succeeds.
     */
    private fun markProfilesKeyless(profileIds: List<Long>) {
        try {
            profileIds.forEach(markKeyless)
        } catch (e: LRRSecureStorageUnavailableException) {
            Log.e(TAG, "Could not record restored profiles as keyless", e)
        }
    }

    private suspend fun restoreArchives(
        rows: List<BackupArchive>,
        ids: Map<Long, Long>,
        onDisk: Map<String, Relink>,
        relinkedIds: MutableMap<String, Long>,
    ): Result {
        val archives = db.archiveLocalStateDao()
        var restored = 0
        var relinked = 0
        var skipped = 0
        for (row in rows.mapNotNull { b -> ids[b.profileId]?.let { b.copy(profileId = it) } }) {
            val local = archives.loadByArcidAndProfile(row.arcid, row.profileId)
            val localDownload = local?.downloadState != null
            // One download row per arcid (C45): a download kept under another profile wins.
            val relink = onDisk[row.arcid]?.takeIf { localDownload || !archives.hasDownloadRow(row.arcid) }
            val merged = BackupMerge.mergeArchive(local, row, relink)
            if (merged != null) {
                if (local == null) archives.insertNew(merged) else archives.update(merged)
                restored++
            }
            if (!localDownload && row.downloadState != null) {
                if (merged?.downloadState != null && relink != null) {
                    relinkedIds[row.arcid] = row.profileId
                    relinked++
                    db.downloadDao().insertDirname(DownloadDirname().apply { arcid = row.arcid; dirname = relink.dirname })
                } else {
                    skipped++
                }
            }
        }
        return Result(archivesRestored = restored, downloadsRelinked = relinked, downloadsSkipped = skipped)
    }

    private suspend fun restoreLabels(labels: List<BackupLabel>) {
        val downloads = db.downloadDao()
        for (l in labels.filter { downloads.findLabelByName(it.label) == null }) {
            downloads.insertLabel(DownloadLabel().apply { label = l.label; time = l.time })
        }
    }

    /** Verify existing copies before entering the restore transaction. */
    private class VerifiedCopies(
        val existing: Map<String, Long>, val imported: Map<String, Long>,
    ) {
        fun localOwners(ids: Map<Long, Long>) = existing + imported.mapNotNull { (id, source) ->
            ids[source]?.let { id to it }
        }
    }

    private suspend fun verifiedCopies(
        backup: LrrBackup, onDisk: Map<String, BackupMerge.Relink>,
    ): VerifiedCopies {
        val ids = backup.tankGroups.flatMap { com.lanraragi.reader.dao.TankGroupReconciler.decode(it.memberIdsJson) }
            .distinct().filter { it in onDisk }
        val result = HashMap<String, Long>()
        val pending = ids.toMutableSet()
        for (chunk in ids.chunked(500)) {
            for (row in db.archiveLocalStateDao().getDownloadsByArcids(chunk)) {
                pending.remove(row.arcid)
                if (row.downloadState != com.lanraragi.reader.dao.DownloadState.FINISH) continue
                val found = onDisk.getValue(row.arcid)
                if (row.downloadRootUri == found.rootUri &&
                    db.downloadDao().loadDirname(row.arcid)?.dirname == found.dirname &&
                    relinker.verified(found, row.arcid, row.serverProfileId)
                ) result[row.arcid] = row.serverProfileId
            }
        }
        val imported = HashMap<String, Long>()
        for (row in backup.archives) {
            if (row.arcid in pending && row.downloadState == com.lanraragi.reader.dao.DownloadState.FINISH.code &&
                relinker.verified(onDisk.getValue(row.arcid), row.arcid, row.profileId)
            ) imported[row.arcid] = row.profileId
        }
        return VerifiedCopies(result, imported)
    }

    /** A tank group comes back when one of its members is a download on this device. */
    private suspend fun restoreTankGroups(
        groups: List<BackupTankGroup>, ids: Map<Long, Long>, reusable: Map<String, Long>,
    ) {
        val dao = db.tankDownloadGroupDao()
        val archives = db.archiveLocalStateDao()
        for (g in groups) {
            val profileId = ids[g.profileId]
            val wanted = profileId != null && dao.getById(g.tankId, profileId) == null &&
                com.lanraragi.reader.dao.TankGroupReconciler.decode(g.memberIdsJson).chunked(500).any {
                    archives.getDownloadsByArcids(it).any { row ->
                        row.serverProfileId == profileId || (reusable[row.arcid] == row.serverProfileId &&
                            row.downloadState == com.lanraragi.reader.dao.DownloadState.FINISH)
                    }
                }
            if (wanted) {
                dao.upsert(TankDownloadGroup(g.tankId, profileId, g.name, g.memberIdsJson, g.createdTime))
            }
        }
    }

    private suspend fun restoreQuickSearches(searches: List<BackupQuickSearch>) {
        val browsing = db.browsingDao()
        val local = browsing.getAllQuickSearch()
        for (q in searches.filter { b -> local.none { BackupMerge.sameQuickSearch(it.name, it.keyword, b) } }) {
            browsing.insertQuickSearch(
                QuickSearch().apply {
                    name = q.name; mode = q.mode; category = q.category; keyword = q.keyword
                    categoryId = q.categoryId; categoryName = q.categoryName; advanceSearch = q.advanceSearch
                    minRating = q.minRating; pageFrom = q.pageFrom; pageTo = q.pageTo; time = q.time
                }
            )
        }
    }

    private suspend fun restoreSearchHistory(entries: List<BackupSearchHistory>, ids: Map<Long, Long>) {
        val browsing = db.browsingDao()
        val local = browsing.getAllSearchHistory().associateBy { it.serverProfileId to it.query }
        for (h in entries) {
            val profileId = ids[h.profileId]
            val existing = profileId?.let { local[it to h.query] }
            if (profileId != null && (existing == null || h.lastUsed > existing.lastUsed)) {
                browsing.upsertSearchHistory(
                    SearchHistoryEntry().apply { query = h.query; serverProfileId = profileId; lastUsed = h.lastUsed }
                )
            }
        }
    }

    private suspend fun restoreAggregates(rows: List<BackupDailyAggregate>, ids: Map<Long, Long>) {
        val stats = db.statsDao()
        val local = stats.getAllDailyAggregates().associateBy { it.epochDay to it.serverProfileId }
        for (a in rows.mapNotNull { b -> ids[b.profileId]?.let { b.copy(profileId = it) } }) {
            val existing = local[a.epochDay to a.profileId]
            if (existing == null) {
                stats.insertDailyAggregateIfAbsent(
                    DailyReadingAggregate().apply {
                        epochDay = a.epochDay; serverProfileId = a.profileId; pagesRead = a.pagesRead; completed = a.completed
                    }
                )
            } else {
                val (pages, completed) = BackupMerge.mergeAggregate(existing.pagesRead, existing.completed, a)
                stats.accumulateDailyAggregate(
                    a.epochDay, a.profileId, pages - existing.pagesRead, completed - existing.completed,
                )
            }
        }
    }

    /** Keys follow [LocalReadingProgress]: `<local profile id>:<arcid>`. */
    private fun mergeReadingProgress(entries: List<BackupReadingProgress>, ids: Map<Long, Long>, legacyOwner: Long?) {
        val all = readingProgress.all
        readingProgress.edit {
            for (e in entries) {
                val owner = if (e.profileId == null) legacyOwner else ids[e.profileId]
                val key = owner?.let { LocalReadingProgress.key(it, e.arcid) }
                val localTs = key?.let { all[it + BackupExporter.TS_SUFFIX] as? Long } ?: 0L
                if (key != null && BackupMerge.backupProgressWins(localTs, key in all, e)) {
                    putInt(key, e.page)
                    putLong(key + BackupExporter.TS_SUFFIX, e.savedAt)
                }
            }
        }
    }

    private companion object {
        const val TAG = "BackupImporter"
        const val LEGACY_PROFILE_ID = 0L
    }
}
