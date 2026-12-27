package com.lanraragi.reader.dao

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class RoomMigrationV33V34Test {
    @Test
    fun migrationTo35PreservesPointersAndStartsWithUnknownSize() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(34) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE DOWNLOAD_DIRNAME (ARCID TEXT NOT NULL PRIMARY KEY, DIRNAME TEXT)")
                    db.execSQL("INSERT INTO DOWNLOAD_DIRNAME VALUES ('book','pages')")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            val db = helper.writableDatabase
            AppDatabase.MIGRATION_34_35.migrate(db)
            db.query("SELECT DIRNAME, SIZE_BYTES, SIZE_GENERATION FROM DOWNLOAD_DIRNAME WHERE ARCID='book'").use {
                it.moveToFirst()
                assertEquals("pages", it.getString(0))
                assertEquals(true, it.isNull(1))
                assertEquals(0L, it.getLong(2))
            }
        }
    }

    @Test
    fun oldGroupRetainsOrderAndAcceptsAnUnrelatedServerWithTheSameId() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(33) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE ARCHIVE_LOCAL_STATE (ARCID TEXT)")
                    AppDatabase.MIGRATION_29_30.migrate(db)
                    db.execSQL("""INSERT INTO TANK_DOWNLOAD_GROUP VALUES ('TANK_1',7,'Old','["b","a"]',123)""")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            val db = helper.writableDatabase
            AppDatabase.MIGRATION_33_34.migrate(db)
            db.execSQL("""INSERT INTO TANK_DOWNLOAD_GROUP VALUES ('TANK_1',8,'Other','["c"]',456)""")
            db.query("SELECT * FROM TANK_DOWNLOAD_GROUP ORDER BY SERVER_PROFILE_ID").use {
                assertEquals(2, it.count)
                it.moveToFirst()
                assertEquals("Old", it.getString(it.getColumnIndexOrThrow("NAME")))
                assertEquals("""["b","a"]""", it.getString(it.getColumnIndexOrThrow("MEMBER_IDS_JSON")))
                assertEquals(123L, it.getLong(it.getColumnIndexOrThrow("CREATED_TIME")))
            }
        }
    }
}
