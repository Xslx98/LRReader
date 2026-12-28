package com.lanraragi.reader.dao

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.PrimaryKey
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase

/** Durable initialization origin and publication fence. Neither is part of a backup. */
@Entity(tableName = "DIRECTION_STATE")
class DirectionState(@PrimaryKey val id: Int, val fresh: Boolean, val epoch: Long, val pending: String?) {
    companion object : RoomDatabase.Callback() {
        override fun onCreate(db: SupportSQLiteDatabase) {
            db.execSQL("INSERT INTO DIRECTION_STATE VALUES (1,1,0,NULL)")
        }
    }
}

@Entity(
    tableName = "DIRECTION_CACHE", primaryKeys = ["profile", "tank", "book"],
    foreignKeys = [ForeignKey(
        entity = ServerProfile::class, parentColumns = ["ID"], childColumns = ["profile"],
        onDelete = ForeignKey.CASCADE,
    )],
)
class DirectionCache(
    val profile: Long, val tank: Boolean, val book: String, val stamp: String,
    val version: Int, val total: Int, val trusted: Int, val updated: Long, val samples: ByteArray,
)

@Entity(
    tableName = "DIRECTION_RULE", primaryKeys = ["profile", "category", "label"],
    foreignKeys = [ForeignKey(
        entity = ServerProfile::class, parentColumns = ["ID"], childColumns = ["profile"],
        onDelete = ForeignKey.CASCADE,
    )],
)
class DirectionRule(
    val profile: Long, val category: Boolean, val label: String, val kind: Int?, val edited: Long, val verified: Boolean,
)
