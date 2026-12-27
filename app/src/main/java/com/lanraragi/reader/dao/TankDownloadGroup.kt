/*
 * Copyright 2026 The LRReader Authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */
package com.lanraragi.reader.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

/**
 * One downloaded tankoubon: the identity + display name + ORDERED member
 * ids behind the downloads list's aggregated tank card. Member download
 * rows carry the matching [ArchiveLocalState.downloadTankId] tag; this
 * row exists so the card renders (name) and the whole-tank composite
 * session can be rebuilt OFFLINE in tank order (member pagecounts come
 * from the member rows' archive_json snapshots).
 *
 * [memberIdsJson] is a kotlinx-serialized `List<String>` of arcids in
 * tank order at download time. It is NOT a membership truth source — the
 * server owns membership; this is the offline snapshot the card reads.
 */
@Entity(tableName = "TANK_DOWNLOAD_GROUP", primaryKeys = ["SERVER_PROFILE_ID", "TANK_ID"])
data class TankDownloadGroup(
    @ColumnInfo(name = "TANK_ID")
    val tankId: String,

    @ColumnInfo(name = "SERVER_PROFILE_ID", defaultValue = "0")
    val serverProfileId: Long = 0L,

    @ColumnInfo(name = "NAME")
    val name: String,

    @ColumnInfo(name = "MEMBER_IDS_JSON")
    val memberIdsJson: String,

    @ColumnInfo(name = "CREATED_TIME", defaultValue = "0")
    val createdTime: Long = 0L,
) {
    val cardKey: String get() = cardKey(tankId, serverProfileId)

    companion object {
        /** Local selection/notification identity. Never use as a server id. */
        fun cardKey(tankId: String, profileId: Long): String = if (profileId == 0L) tankId else "$tankId@$profileId"

        /**
         * "Newest" for an arcid two groups share: the later [createdTime],
         * then the larger [tankId] (tank ids carry their creation second).
         * Must match the ORDER BY of [TankDownloadGroupDao.observeAll].
         */
        val NEWEST_FIRST: Comparator<TankDownloadGroup> =
            compareByDescending<TankDownloadGroup> { it.createdTime }.thenByDescending { it.tankId }.thenByDescending { it.serverProfileId }
    }
}

@Dao
interface TankDownloadGroupDao {

    @Upsert
    suspend fun upsert(group: TankDownloadGroup)

    @Query("DELETE FROM TANK_DOWNLOAD_GROUP WHERE TANK_ID = :tankId AND SERVER_PROFILE_ID = :profileId")
    suspend fun delete(tankId: String, profileId: Long)

    @Query("SELECT * FROM TANK_DOWNLOAD_GROUP WHERE TANK_ID = :tankId AND SERVER_PROFILE_ID = :profileId")
    suspend fun getById(tankId: String, profileId: Long): TankDownloadGroup?

    /**
     * Newest first ([TankDownloadGroup.NEWEST_FIRST]): two groups created in
     * the same millisecond keep one order, so the download list folds a
     * shared member into the same card the boot rebuild tags it with.
     */
    @Query("SELECT * FROM TANK_DOWNLOAD_GROUP ORDER BY CREATED_TIME DESC, TANK_ID DESC, SERVER_PROFILE_ID DESC")
    fun observeAll(): Flow<List<TankDownloadGroup>>

    @Query("SELECT * FROM TANK_DOWNLOAD_GROUP WHERE TANK_ID = :tankId")
    suspend fun matching(tankId: String): List<TankDownloadGroup>

    @Query("SELECT * FROM TANK_DOWNLOAD_GROUP")
    suspend fun getAll(): List<TankDownloadGroup>

    /**
     * Read-modify-write of one group row in a single transaction, so two
     * concurrent member removals (or a removal racing a reconcile) cannot
     * each write back a list missing the other's change. [transform]
     * returns the new row, or null to delete it; it runs inside the
     * transaction, so keep it pure. Returns the written row (null when
     * deleted or absent).
     */
    @Transaction
    suspend fun modify(tankId: String, profileId: Long, transform: (TankDownloadGroup) -> TankDownloadGroup?): TankDownloadGroup? {
        val group = getById(tankId, profileId) ?: return null
        val next = transform(group)
        if (next == null) delete(tankId, profileId) else upsert(next)
        return next
    }
}
