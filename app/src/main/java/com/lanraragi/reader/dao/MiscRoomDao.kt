package com.lanraragi.reader.dao

import androidx.room.*
import kotlinx.coroutines.flow.Flow

/**
 * Room DAO for misc tables: SERVER_PROFILES.
 */
@Dao
interface MiscRoomDao {
    @Query("UPDATE DIRECTION_STATE SET pending=:payload WHERE id=1")
    suspend fun pendingDirections(payload: String?)

    @Query("SELECT * FROM DIRECTION_RULE WHERE profile=:profile")
    suspend fun directionRules(profile: Long): List<DirectionRule>

    @Query("SELECT * FROM DIRECTION_RULE")
    suspend fun allDirectionRules(): List<DirectionRule>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putDirectionRules(changes: List<DirectionRule>)

    @Query("SELECT * FROM DIRECTION_STATE WHERE id=1")
    suspend fun directionState(): DirectionState

    @Query("UPDATE DIRECTION_STATE SET epoch=epoch+1 WHERE id=1")
    suspend fun fenceDirectionJobs()

    @Query("SELECT * FROM DIRECTION_CACHE WHERE profile=:profile AND tank=0 AND book IN (:ids)")
    @androidx.annotation.WorkerThread
    fun memberGeometry(profile: Long, ids: List<String>): List<DirectionCache>

    @Query("SELECT * FROM DIRECTION_CACHE WHERE profile=:profile AND tank=:tank AND book=:book")
    @androidx.annotation.WorkerThread
    fun directionCache(profile: Long, tank: Boolean, book: String): DirectionCache?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    @androidx.annotation.WorkerThread
    fun putDirectionCache(row: DirectionCache)

    @Query("DELETE FROM DIRECTION_CACHE WHERE profile=:profile AND tank=:tank AND book=:book")
    @androidx.annotation.WorkerThread
    fun removeDirectionCache(profile: Long, tank: Boolean, book: String)

    @Query("DELETE FROM DIRECTION_CACHE")
    @androidx.annotation.WorkerThread
    fun clearDirectionCache()

    @Query("SELECT COUNT(*) FROM DIRECTION_CACHE")
    @androidx.annotation.WorkerThread
    fun directionCount(): Int

    // Replacements get a new rowid. Evict untrusted records first without relying on wall clock ordering.
    @Query("DELETE FROM DIRECTION_CACHE WHERE rowid IN (SELECT rowid FROM DIRECTION_CACHE ORDER BY trusted>0, rowid LIMIT 128)")
    @androidx.annotation.WorkerThread
    fun trimDirectionCache()


    @Query("SELECT * FROM BOOK_PREFERENCE WHERE profile=:profile AND tank=:tank AND book=:book")
    suspend fun bookFields(profile: Long, tank: Boolean, book: String): List<BookField>

    @Query("SELECT * FROM BOOK_PREFERENCE")
    suspend fun allBookFields(): List<BookField>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun putBookFields(rows: List<BookField>)

    @Transaction
    suspend fun editBook(key: BookKey, changes: Map<String, Int?>, now: Long): Boolean {
        if (findProfileById(key.profile) == null) return false
        val prior = bookFields(key.profile, key.tank, key.book).associateBy { it.field }
        putBookFields(changes.map { (name, value) ->
            val edited = maxOf(now, (prior[name]?.edited ?: -1L) + 1)
            BookField(key.profile, key.tank, key.book, name, value, edited).also { it.validate() }
        })
        return true
    }

    // --- SERVER_PROFILES ---

    @Query("SELECT * FROM SERVER_PROFILES ORDER BY NAME ASC")
    suspend fun getAllServerProfiles(): List<ServerProfile>

    /**
     * Reactive variant of [getAllServerProfiles]. Used by `ProfileLookupCache`
     * to keep an in-memory snapshot fresh — interceptors and the download
     * worker need synchronous lookups by id / host that cannot await DB I/O.
     */
    @Query("SELECT * FROM SERVER_PROFILES ORDER BY NAME ASC")
    fun observeAllProfiles(): Flow<List<ServerProfile>>

    @Query("SELECT * FROM SERVER_PROFILES WHERE IS_ACTIVE = 1 LIMIT 1")
    suspend fun getActiveProfile(): ServerProfile?

    @Query("SELECT * FROM SERVER_PROFILES WHERE URL = :url LIMIT 1")
    suspend fun findProfileByUrl(url: String): ServerProfile?

    @Query("SELECT * FROM SERVER_PROFILES WHERE ID = :id LIMIT 1")
    suspend fun findProfileById(id: Long): ServerProfile?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertServerProfile(profile: ServerProfile): Long

    @Update
    suspend fun updateServerProfile(profile: ServerProfile)

    @Delete
    suspend fun deleteServerProfile(profile: ServerProfile)

    /** Atomically make [id] the sole active profile — avoids the deactivate-then-activate
     *  window where a crash could leave zero (or two) active profiles. */
    @Query("UPDATE SERVER_PROFILES SET IS_ACTIVE = CASE WHEN ID = :id THEN 1 ELSE 0 END")
    suspend fun setActiveProfileExclusive(id: Long)

    /**
     * Inserts [profile] and makes it the sole active one in one transaction.
     * [beforeCommit] runs last inside it with the new id (the API-key write):
     * a failed row write never reaches it, and if it throws nothing commits.
     */
    @Transaction
    suspend fun insertActive(profile: ServerProfile, beforeCommit: (Long) -> Unit): Long {
        val id = insertServerProfile(profile.copy(id = 0, isActive = false))
        setActiveProfileExclusive(id)
        beforeCommit(id)
        return id
    }

    /** [insertActive] for an existing row: the update, the activation and [beforeCommit] commit together. */
    @Transaction
    suspend fun updateActive(profile: ServerProfile, beforeCommit: (Long) -> Unit) {
        updateServerProfile(profile)
        setActiveProfileExclusive(profile.id)
        beforeCommit(profile.id)
    }

    /** Updates [profile] and runs [beforeCommit] (the API-key write) in one transaction, as [insertActive]. */
    @Transaction
    suspend fun updateWithKey(profile: ServerProfile, beforeCommit: (Long) -> Unit) {
        updateServerProfile(profile)
        beforeCommit(profile.id)
    }
}
