package com.lanraragi.reader.dao

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/** A book id is a 40-hex archive id or a TANK_ id. The two namespaces are disjoint. */
@Entity(
    tableName = "SHELF_BOOK", primaryKeys = ["profile", "book"],
    foreignKeys = [ForeignKey(
        entity = ServerProfile::class, parentColumns = ["ID"], childColumns = ["profile"], onDelete = ForeignKey.CASCADE,
    )],
)
class ShelfBook(
    val profile: Long, val book: String, val snapshot: String,
    val page: Int, val fraction: Float?, val activity: Long,
) {
    @delegate:androidx.room.Ignore
    val archive by lazy { requireNotNull(HistoryRepository.decodeOrNull(snapshot)) }
    // A non-null anchor on the final page means its lower portion or other half remains unread.
    val finished get() = fraction == null && page >= 0 && page + 1 >= archive.pagecount
}

/** Identifier only. The empty key clears a profile, and a reserved key marks completed seeding. */
@Entity(
    tableName = "SHELF_HIDE", primaryKeys = ["profile", "book"],
    foreignKeys = [ForeignKey(
        entity = ServerProfile::class, parentColumns = ["ID"], childColumns = ["profile"], onDelete = ForeignKey.CASCADE,
    )],
)
class ShelfHide(val profile: Long, val book: String, val edited: Long)

/** A null name is a deletion. The built-in queue has the empty string name, localized at display time. */
@Entity(
    tableName = "READING_QUEUE", primaryKeys = ["profile", "queueId"],
    foreignKeys = [ForeignKey(
        entity = ServerProfile::class, parentColumns = ["ID"], childColumns = ["profile"], onDelete = ForeignKey.CASCADE,
    )],
)
class ReadingQueue(val profile: Long, val queueId: String, val name: String?, val edited: Long, val ordered: Long)

/** A negative position is a tombstone. A reorder never alters the membership timestamp. */
@Entity(
    tableName = "QUEUE_ITEM", primaryKeys = ["profile", "queueId", "book"],
    foreignKeys = [ForeignKey(
        entity = ServerProfile::class, parentColumns = ["ID"], childColumns = ["profile"], onDelete = ForeignKey.CASCADE,
    )],
)
class QueueItem(val profile: Long, val queueId: String, val book: String, val position: Int, val edited: Long)

/** Only used inside Room's off-main transaction executor by ShelfStore and backup. */
@Dao
interface ShelfDao {
    @Query("SELECT * FROM SHELF_BOOK WHERE profile=:profile ORDER BY activity DESC, book")
    fun books(profile: Long): List<ShelfBook>

    @Query(
        """SELECT b.* FROM QUEUE_ITEM q JOIN QUEUE_ITEM a ON q.profile=a.profile AND q.queueId=a.queueId
        JOIN SHELF_BOOK b ON q.profile=b.profile AND q.book=b.book
        WHERE a.profile=:profile AND a.queueId=:queue AND a.book=:book AND a.position>=0 AND q.position>a.position
        ORDER BY q.position, q.book LIMIT 32 OFFSET :offset"""
    )
    fun following(profile: Long, queue: String, book: String, offset: Int = 0): List<ShelfBook>

    @Query("SELECT * FROM SHELF_BOOK WHERE profile=:profile AND book=:id")
    fun book(profile: Long, id: String): ShelfBook?

    @Query("SELECT MAX(edited) FROM SHELF_HIDE WHERE profile=:profile AND book IN ('', :id)")
    fun hidden(profile: Long, id: String): Long?

    @Query("DELETE FROM QUEUE_ITEM WHERE profile=:profile AND queueId=:id")
    fun dropItems(profile: Long, id: String)

    @Query("SELECT * FROM SHELF_HIDE WHERE profile=:profile")
    fun hides(profile: Long): List<ShelfHide>

    @Query("SELECT * FROM READING_QUEUE WHERE profile=:profile ORDER BY queueId")
    fun queues(profile: Long): List<ReadingQueue>

    @Query("SELECT * FROM QUEUE_ITEM WHERE profile=:profile ORDER BY queueId, position, book")
    fun items(profile: Long): List<QueueItem>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putBooks(rows: List<ShelfBook>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putHides(rows: List<ShelfHide>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putQueues(rows: List<ReadingQueue>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    fun putItems(rows: List<QueueItem>)
}
