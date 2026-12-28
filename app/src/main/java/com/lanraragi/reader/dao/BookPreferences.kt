package com.lanraragi.reader.dao

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.async
import androidx.room.Entity
import androidx.room.ForeignKey
import com.lanraragi.reader.settings.ReadingSettings as Keys

/** Distinguish an archive opened alone from the same archive inside a composite session. */
data class BookKey(val profile: Long, val tank: Boolean, val book: String)

/** A null value is a deliberate reset. Absent fields have never been edited. */
@Entity(
    tableName = "BOOK_PREFERENCE",
    primaryKeys = ["profile", "tank", "book", "field"],
    foreignKeys = [ForeignKey(
        entity = ServerProfile::class, parentColumns = ["ID"], childColumns = ["profile"],
        onDelete = ForeignKey.CASCADE,
    )],
)
class BookField(
    val profile: Long, val tank: Boolean, val book: String, val field: String,
    val value: Int?, val edited: Long,
) {
    fun validate() {
        val range = when (field) {
            "comic_type" -> 0..3
            "comic_mute" -> 0..1
            Keys.KEY_READING_DIRECTION, Keys.KEY_SPREAD_READING -> 0..2
            Keys.KEY_PAGE_SCALING, Keys.KEY_START_POSITION -> 0..4
            Keys.KEY_SPLIT_WIDE_PAGES, Keys.KEY_SPREAD_FIRST_PAGE_ALONE, Keys.KEY_STRAIGHTEN_SIDEWAYS -> 0..1
            else -> throw IllegalArgumentException("Unknown layout field")
        }
        require(value == null || value in range)
        require(profile > 0 && book.isNotBlank() && edited in 0 until Long.MAX_VALUE)
    }

    fun supersedes(local: BookField?) = local == null || edited > local.edited ||
        (edited == local.edited && value == null && local.value != null)
}

class BookPreferences(private val dao: MiscRoomDao) {
    private val lock = Mutex()

    suspend fun read(key: BookKey): Map<String, Int> = lock.withLock {
        dao.bookFields(key.profile, key.tank, key.book).mapNotNull { field ->
            field.value?.let { field.field to it }
        }.toMap()
    }

    suspend fun edit(key: BookKey, changes: Map<String, Int?>, now: Long = System.currentTimeMillis()): Boolean =
        lock.withLock { dao.editBook(key, changes, now) }

    /** Queue before returning to the activity, so a recreated reader waits for its own last edit. */
    fun enqueue(key: BookKey, changes: Map<String, Int?>) =
        com.lanraragi.reader.ServiceRegistry.coroutineModule.ioScope.async(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
            com.lanraragi.reader.util.suspendRunCatching { edit(key, changes) }.onFailure {
                android.util.Log.e("BookPreferences", "Could not persist reader layout", it)
            }.getOrDefault(false)
        }
}
