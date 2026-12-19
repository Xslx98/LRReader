package com.lanraragi.reader.dao

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Audit 2026-12-18 D-G4: MIGRATION_20_21 rebuilds DOWNLOADS, HISTORY and
 * LOCAL_FAVORITES (GID gains its default) by copying every row into a new
 * table and dropping the old one. A copy that loses a column or a table's
 * rows is unrecoverable on the user's device, so each table's rows are
 * followed through; a row without an arcid cannot be addressed and is left
 * behind.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class RoomMigrationV20V21Test {

    private lateinit var db: SupportSQLiteDatabase

    @After
    fun tearDown() {
        if (::db.isInitialized && db.isOpen) db.close()
    }

    /** The columns the three tables share at v20, in table order. */
    private val shared = "ARCID, GID, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER, RATING, SIMPLE_LANGUAGE, SERVER_PROFILE_ID"

    private val extra = mapOf(
        "DOWNLOADS" to "STATE, LEGACY, TIME, LABEL, ARCHIVE_URI",
        "HISTORY" to "MODE, TIME",
        "LOCAL_FAVORITES" to "TIME",
    )

    /** The v20 tables as MIGRATION_19_20 leaves them: ARCID is the key, GID has no default. */
    private fun createV20Database(): SupportSQLiteDatabase {
        val config = SupportSQLiteOpenHelper.Configuration.builder(ApplicationProvider.getApplicationContext())
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(20) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    val common = "ARCID TEXT NOT NULL, GID INTEGER NOT NULL, TITLE TEXT, TITLE_JPN TEXT, THUMB TEXT, " +
                        "CATEGORY INTEGER NOT NULL DEFAULT 0, POSTED TEXT, UPLOADER TEXT, RATING REAL NOT NULL DEFAULT 0, " +
                        "SIMPLE_LANGUAGE TEXT, SERVER_PROFILE_ID INTEGER NOT NULL DEFAULT 0"
                    db.execSQL(
                        "CREATE TABLE DOWNLOADS ($common, STATE INTEGER NOT NULL DEFAULT 0, LEGACY INTEGER NOT NULL DEFAULT 0, " +
                            "TIME INTEGER NOT NULL DEFAULT 0, LABEL TEXT, ARCHIVE_URI TEXT, PRIMARY KEY (ARCID))",
                    )
                    db.execSQL(
                        "CREATE TABLE HISTORY ($common, MODE INTEGER NOT NULL DEFAULT 0, " +
                            "TIME INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (ARCID))",
                    )
                    db.execSQL("CREATE TABLE LOCAL_FAVORITES ($common, TIME INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (ARCID))")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit
            })
            .build()
        return FrameworkSQLiteOpenHelperFactory().create(config).writableDatabase
    }

    private fun insert(table: String, arcid: String, tail: String) {
        db.execSQL(
            "INSERT INTO $table ($shared, ${extra.getValue(table)}) VALUES " +
                "('$arcid', 7, 'Title $arcid', 'JP $arcid', 'thumb-$arcid', 3, '2024', 'up', 4.5, 'en', 2, $tail)",
        )
    }

    /** Every column of every row of [table], as text, ordered by arcid. */
    private fun rows(table: String): List<List<String?>> {
        val columns = "$shared, ${extra.getValue(table)}"
        return db.query("SELECT $columns FROM $table ORDER BY ARCID").use { c ->
            generateSequence { if (c.moveToNext()) List(c.columnCount) { c.getString(it) } else null }.toList()
        }
    }

    private fun indexesOf(table: String): Set<String> =
        db.query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = '$table'").use { c ->
            generateSequence { if (c.moveToNext()) c.getString(0) else null }.toSet()
        }

    @Test
    fun everyRowOfTheThreeTables_keepsAllItsColumns_andARowWithoutAnArcidIsLeftBehind() {
        db = createV20Database()
        insert("DOWNLOADS", "d1", "3, 1, 1700, 'label', 'content://a'")
        insert("DOWNLOADS", "d2", "0, 0, 1800, NULL, NULL")
        insert("DOWNLOADS", "", "0, 0, 1, NULL, NULL")
        insert("HISTORY", "h1", "2, 2700")
        insert("HISTORY", "", "0, 1")
        insert("LOCAL_FAVORITES", "f1", "3700")
        insert("LOCAL_FAVORITES", "f2", "3800")
        insert("LOCAL_FAVORITES", "", "1")

        AppDatabase.MIGRATION_20_21.migrate(db)

        fun common(arcid: String) =
            listOf(arcid, "7", "Title $arcid", "JP $arcid", "thumb-$arcid", "3", "2024", "up", "4.5", "en", "2")
        assertEquals(
            listOf(
                common("d1") + listOf("3", "1", "1700", "label", "content://a"),
                common("d2") + listOf("0", "0", "1800", null, null),
            ),
            rows("DOWNLOADS"),
        )
        assertEquals(listOf(common("h1") + listOf("2", "2700")), rows("HISTORY"))
        assertEquals(
            listOf(common("f1") + listOf("3700"), common("f2") + listOf("3800")),
            rows("LOCAL_FAVORITES"),
        )
    }

    @Test
    fun theRebuiltTables_getTheirIndexesBack_andGidMayBeLeftOut() {
        db = createV20Database()

        AppDatabase.MIGRATION_20_21.migrate(db)

        assertTrue(
            indexesOf("DOWNLOADS").containsAll(
                setOf("index_DOWNLOADS_SERVER_PROFILE_ID", "index_DOWNLOADS_TIME", "index_DOWNLOADS_LABEL"),
            ),
        )
        assertTrue(indexesOf("HISTORY").containsAll(setOf("index_HISTORY_SERVER_PROFILE_ID", "index_HISTORY_TIME")))
        assertTrue(indexesOf("LOCAL_FAVORITES").contains("index_LOCAL_FAVORITES_TIME"))
        // What the migration is for: a row written without GID is accepted.
        for (table in extra.keys) db.execSQL("INSERT INTO $table (ARCID) VALUES ('no-gid')")
        assertEquals(listOf("0", "0", "0"), extra.keys.map { rows(it).single()[1] })
    }
}
