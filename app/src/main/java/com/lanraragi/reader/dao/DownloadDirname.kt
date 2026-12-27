package com.lanraragi.reader.dao

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "DOWNLOAD_DIRNAME")
class DownloadDirname(
    @PrimaryKey
    @ColumnInfo(name = "ARCID")
    var arcid: String = "",

    @ColumnInfo(name = "DIRNAME")
    var dirname: String? = null,

    @ColumnInfo(name = "SIZE_GENERATION", defaultValue = "0")
    var generation: Long = kotlin.random.Random.nextLong(),

    @ColumnInfo(name = "SIZE_BYTES")
    var bytes: Long? = null,

    @ColumnInfo(name = "SIZE_PATH")
    var measuredPath: String? = null,

    @ColumnInfo(name = "SIZE_MTIME")
    var modified: Long? = null,
)
