package com.lanraragi.reader.dao

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DirectionMigrationTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun upgradePreservesPinsAndRecordsOriginWithoutWritingPreferences() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(context)
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(37) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE SERVER_PROFILES (ID INTEGER NOT NULL PRIMARY KEY)")
                    db.execSQL("INSERT INTO SERVER_PROFILES VALUES (23),(24)")
                    AppDatabase.MIGRATION_35_36.migrate(db)
                    AppDatabase.MIGRATION_36_37.migrate(db)
                    db.execSQL("INSERT INTO BOOK_PREFERENCE VALUES (23,0,'a','reading_direction',1,3)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            val db = helper.writableDatabase
            db.setForeignKeyConstraintsEnabled(true)
            AppDatabase.MIGRATION_37_38.migrate(db)
            assertEquals(0, db.number("SELECT fresh FROM DIRECTION_STATE"))
            assertEquals(1, db.number("SELECT value FROM BOOK_PREFERENCE"))
            for (profile in 23..24) {
                db.execSQL("INSERT INTO DIRECTION_CACHE VALUES ($profile,0,'a','stamp',1,1,0,1,X'00')")
                db.execSQL("INSERT INTO DIRECTION_RULE VALUES ($profile,0,'tag',1,2,0)")
            }
            db.execSQL("DELETE FROM SERVER_PROFILES WHERE ID=24")
            for (table in listOf("DIRECTION_CACHE", "DIRECTION_RULE")) {
                assertEquals(23, db.number("SELECT SUM(profile) FROM $table"))
            }
        }
    }

    @Test
    fun creationMarkerIsDurableAcrossReopen() {
        val name = "direction-test.db"
        context.deleteDatabase(name)
        repeat(2) {
            val room = AppDatabase.build(context, name)
            try {
                assertEquals(1, room.openHelper.writableDatabase.number("SELECT fresh FROM DIRECTION_STATE"))
            } finally {
                room.close()
            }
        }
    }

    private fun SupportSQLiteDatabase.number(sql: String) = query(sql).use {
        assertTrue(it.moveToFirst())
        it.getInt(0)
    }
}
