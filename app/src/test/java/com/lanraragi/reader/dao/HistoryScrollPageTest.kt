package com.lanraragi.reader.dao

import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Schema v33 keeps the page a scroll fraction was measured on
 * (HISTORY_SCROLL_PAGE), and [SavedScroll.fractionOn] restores the fraction
 * only on that page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class HistoryScrollPageTest {

    @Test
    fun a_fraction_restores_on_its_own_page() {
        assertEquals(0.4f, SavedScroll(page = 6, fraction = 0.4f).fractionOn(6))
    }

    @Test
    fun a_fraction_from_another_page_restores_the_page_top() {
        assertEquals(0f, SavedScroll(page = 6, fraction = 0.4f).fractionOn(7))
        assertEquals(0f, SavedScroll(page = 6, fraction = 0.4f).fractionOn(5))
    }

    @Test
    fun a_fraction_saved_before_v33_applies_to_any_page() {
        assertEquals(0.4f, SavedScroll(page = null, fraction = 0.4f).fractionOn(9))
    }

    @Test
    fun nothing_saved_is_the_page_top() {
        assertEquals(0f, SavedScroll(page = null, fraction = null).fractionOn(0))
        assertEquals(0f, SavedScroll(page = 3, fraction = null).fractionOn(3))
    }

    @Test
    fun migration32to33_addsANullablePage_keepingTheFraction() {
        val config = SupportSQLiteOpenHelper.Configuration.builder(
            ApplicationProvider.getApplicationContext()
        )
            .name(null)
            .callback(object : SupportSQLiteOpenHelper.Callback(32) {
                override fun onCreate(db: SupportSQLiteDatabase) {
                    db.execSQL(
                        "CREATE TABLE `ARCHIVE_LOCAL_STATE` (`ARCID` TEXT NOT NULL, " +
                            "`SERVER_PROFILE_ID` INTEGER NOT NULL DEFAULT 0, `ARCHIVE_JSON` TEXT NOT NULL, " +
                            "`HISTORY_SCROLL_FRACTION` REAL, PRIMARY KEY(`ARCID`, `SERVER_PROFILE_ID`))"
                    )
                    db.execSQL("INSERT INTO ARCHIVE_LOCAL_STATE VALUES ('a', 1, '{}', 0.25)")
                }

                override fun onUpgrade(db: SupportSQLiteDatabase, old: Int, new: Int) = Unit
            })
            .build()
        val sql = FrameworkSQLiteOpenHelperFactory().create(config).writableDatabase
        try {
            AppDatabase.MIGRATION_32_33.migrate(sql)

            sql.query("SELECT HISTORY_SCROLL_FRACTION, HISTORY_SCROLL_PAGE FROM ARCHIVE_LOCAL_STATE").use {
                assertTrue(it.moveToFirst())
                assertEquals(0.25f, it.getFloat(0))
                assertTrue(it.isNull(1))
            }
        } finally {
            sql.close()
        }
    }
}
