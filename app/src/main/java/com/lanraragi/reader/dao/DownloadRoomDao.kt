package com.lanraragi.reader.dao

import androidx.room.*

/**
 * Room DAO for the residual download-related tables: DOWNLOAD_DIRNAME
 * and DOWNLOAD_LABELS.
 *
 * The DOWNLOADS table itself is gone post-L1; download rows live on
 * `ARCHIVE_LOCAL_STATE` and are accessed via [ArchiveLocalStateDao].
 * The two tables that survive carry distinct concerns —
 * `arcid → on-disk dirname` mapping and label metadata respectively.
 */
@Dao
interface DownloadRoomDao {

    // --- DOWNLOAD_DIRNAME ---

    @Query("SELECT * FROM DOWNLOAD_DIRNAME WHERE ARCID = :arcid")
    suspend fun loadDirname(arcid: String): DownloadDirname?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDirname(dirname: DownloadDirname)

    @Update
    suspend fun updateDirname(dirname: DownloadDirname)

    @Query("SELECT * FROM DOWNLOAD_DIRNAME WHERE DIRNAME IS NOT NULL")
    suspend fun loadAllDirnames(): List<DownloadDirname>

    @Query("SELECT DIRNAME FROM DOWNLOAD_DIRNAME WHERE DIRNAME IS NOT NULL")
    suspend fun loadAllDirnameValues(): List<String>

    @Query("DELETE FROM DOWNLOAD_DIRNAME WHERE ARCID = :arcid")
    suspend fun deleteDirnameByKey(arcid: String)

    // --- DOWNLOAD_LABELS ---

    // TIME is the labels' order (a drag rewrites it); labels made in the
    // same millisecond share one, and _id keeps their order defined.
    @Query("SELECT * FROM DOWNLOAD_LABELS ORDER BY TIME ASC, _id ASC")
    suspend fun getAllDownloadLabels(): List<DownloadLabel>

    @Insert
    suspend fun insertLabel(label: DownloadLabel): Long

    @Query("UPDATE DOWNLOAD_LABELS SET LABEL = :label WHERE _id = :id")
    suspend fun renameLabel(id: Long, label: String)

    @Update
    suspend fun updateLabels(list: List<DownloadLabel>)

    @Delete
    suspend fun deleteLabel(label: DownloadLabel)

    @Query("SELECT * FROM DOWNLOAD_LABELS WHERE LABEL = :label LIMIT 1")
    suspend fun findLabelByName(label: String): DownloadLabel?

    @Insert
    suspend fun insertLabels(labels: List<DownloadLabel>): List<Long>
}
