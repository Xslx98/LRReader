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

    @Query(
        """SELECT * FROM DOWNLOAD_DIRNAME WHERE ARCID = :id
        AND EXISTS (SELECT 1 FROM ARCHIVE_LOCAL_STATE WHERE ARCID = :id AND SERVER_PROFILE_ID = :owner
        AND (DOWNLOAD_STATE = 3) = :finished AND DOWNLOAD_ROOT_URI IS :root)"""
    )
    suspend fun sizePointer(id: String, owner: Long, root: String?, finished: Boolean): DownloadDirname?

    @Query(
        """UPDATE DOWNLOAD_DIRNAME SET SIZE_BYTES = NULL, SIZE_GENERATION = random()
        WHERE ARCID IN (SELECT ARCID FROM ARCHIVE_LOCAL_STATE
        WHERE DOWNLOAD_STATE IS NOT NULL AND DOWNLOAD_ROOT_URI IS NULL)"""
    )
    suspend fun invalidateUnrootedSizes()

    @Query("UPDATE DOWNLOAD_DIRNAME SET SIZE_BYTES = NULL, SIZE_GENERATION = random() WHERE ARCID = :id")
    suspend fun invalidateSize(id: String)

    @Query("UPDATE DOWNLOAD_DIRNAME SET SIZE_BYTES = NULL WHERE ARCID = :id AND SIZE_GENERATION = :generation")
    suspend fun prepareRepair(id: String, generation: Long): Int

    @Query(
        """UPDATE DOWNLOAD_DIRNAME SET SIZE_BYTES = :bytes, SIZE_PATH = :path, SIZE_MTIME = :modified
        WHERE ARCID = :id AND SIZE_GENERATION = :generation
        AND EXISTS (SELECT 1 FROM ARCHIVE_LOCAL_STATE WHERE ARCID = :id AND SERVER_PROFILE_ID = :owner
        AND DOWNLOAD_STATE = 3 AND DOWNLOAD_ROOT_URI IS :root)"""
    )
    suspend fun publishSize(
        id: String, owner: Long, root: String?, generation: Long,
        path: String, modified: Long, bytes: Long,
    ): Int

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
