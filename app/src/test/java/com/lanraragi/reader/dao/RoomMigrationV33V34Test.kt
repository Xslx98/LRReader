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
    fun migrationFrom36PreservesBookOverridesAndCascadesOnlyTheDeletedProfile() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(36) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE SERVER_PROFILES (ID INTEGER NOT NULL PRIMARY KEY, NAME TEXT)")
                    db.execSQL("INSERT INTO SERVER_PROFILES VALUES (1,'Home'),(2,'Other')")
                    AppDatabase.MIGRATION_35_36.migrate(db)
                    db.execSQL("INSERT INTO BOOK_PREFERENCE VALUES (2,0,'b','f',1,3)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            val db = helper.writableDatabase
            db.setForeignKeyConstraintsEnabled(true)
            AppDatabase.MIGRATION_36_37.migrate(db)
            for (profile in 1..2) {
                db.execSQL("INSERT INTO SHELF_BOOK VALUES ($profile,'b','{}',1,0.5,7)")
                db.execSQL("INSERT INTO SHELF_HIDE VALUES ($profile,'b',8)")
                db.execSQL("INSERT INTO READING_QUEUE VALUES ($profile,'later','',0,8)")
                db.execSQL("INSERT INTO QUEUE_ITEM VALUES ($profile,'later','b',0,8)")
            }
            db.execSQL("DELETE FROM SERVER_PROFILES WHERE ID=1")
            for (table in listOf("BOOK_PREFERENCE", "SHELF_BOOK", "SHELF_HIDE", "READING_QUEUE", "QUEUE_ITEM")) {
                db.query("SELECT profile FROM $table").use {
                    assertEquals(1, it.count)
                    it.moveToFirst()
                    assertEquals(2L, it.getLong(0))
                }
            }
        }
    }

    @Test
    fun migrationFrom35KeepsProfilesAndScopesResetsToTheirOwner() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(35) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL("CREATE TABLE SERVER_PROFILES (ID INTEGER NOT NULL PRIMARY KEY, NAME TEXT)")
                    db.execSQL("INSERT INTO SERVER_PROFILES VALUES (1,'Home'),(2,'Other')")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            }).build()
        FrameworkSQLiteOpenHelperFactory().create(config).use { helper ->
            val db = helper.writableDatabase
            db.setForeignKeyConstraintsEnabled(true)
            AppDatabase.MIGRATION_35_36.migrate(db)
            db.execSQL("INSERT INTO BOOK_PREFERENCE VALUES (1,0,'b','f',1,1),(2,0,'b','f',1,2),(1,1,'b','f',0,3)")
            db.execSQL("INSERT OR REPLACE INTO BOOK_PREFERENCE VALUES (2,0,'b','f',NULL,4)")
            db.query("SELECT * FROM BOOK_PREFERENCE").use { assertEquals(3, it.count) }
            db.execSQL("DELETE FROM SERVER_PROFILES WHERE ID=1")
            db.query("SELECT NAME, value, edited FROM BOOK_PREFERENCE JOIN SERVER_PROFILES ON ID=profile").use {
                assertEquals(1, it.count)
                it.moveToFirst()
                assertEquals("Other", it.getString(0))
                assertEquals(true, it.isNull(1))
                assertEquals(4L, it.getLong(2))
            }
        }
    }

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
