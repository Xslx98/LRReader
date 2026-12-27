package com.lanraragi.reader.ui.reader

import android.content.Intent
import android.os.Bundle
import com.lanraragi.reader.dao.QueueCursor
import com.lanraragi.reader.testArchive
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.framework.lib.glgallery.ScrollPosition
import com.lanraragi.reader.ui.GalleryActivity
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The reader's own scroll position: what a jump records, and the page a
 * recreated reader treats as where it is.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class ReaderScrollPositionTest {

    @Test
    fun queueLaunchSurvivesLockAndOnlyItsOwnRecreation() {
        val book = testArchive("a", "Story", serverProfileId = 7)
        val cursor = QueueCursor(7, "later", "a", false)
        val normal = Intent().putExtra(GalleryActivity.KEY_ARCHIVE, book)
        val intent = Intent(normal).putExtra(QueueCursor.KEY, cursor.bundle()).putExtra(QueueCursor.OFFSET, 0.3f)
        val launch = ReaderLaunch().apply { readIntent(intent) }
        assertEquals(0.3f, launch.shelfOffset)
        val state = Bundle().also(launch::save)
        val locked = ReaderLaunch.resumeIntent(org.robolectric.RuntimeEnvironment.getApplication(), intent, 2)
        val restored = ReaderLaunch().apply { readIntent(locked) }
        assertEquals(cursor.token, restored.cursor?.token)
        assertEquals(null, restored.shelfOffset)
        restored.restore(state, 2, locked)
        assertEquals(cursor.token, restored.cursor?.token)
        restored.restore(state, 2, normal)
        assertEquals(null, restored.cursor)
        val other = Intent(normal).putExtra(QueueCursor.KEY, QueueCursor(7, "later", "a", true).bundle())
        restored.restore(state, 2, other)
        assertEquals(null, restored.cursor)
    }

    @Test
    fun `vertical mode keeps the page and its fraction`() {
        assertEquals(
            ScrollPosition(7, 0.4f),
            scrollPositionIn(ScrollPosition(7, 0.4f), GalleryView.LAYOUT_TOP_TO_BOTTOM),
        )
    }

    @Test
    fun `pager modes keep the page with no fraction`() {
        for (mode in listOf(GalleryView.LAYOUT_LEFT_TO_RIGHT, GalleryView.LAYOUT_RIGHT_TO_LEFT)) {
            assertEquals(ScrollPosition(7, 0f), scrollPositionIn(ScrollPosition(7, 0.4f), mode))
        }
    }

    @Test
    fun `a recreated reader opens where it was, not on the launch's explicit page`() {
        // Opened from a thumbnail on page 2, read on to page 10, then recreated.
        val state = Bundle().apply { putInt(GalleryActivity.KEY_PAGE, 2) }
        val launch = ReaderLaunch().apply { restore(state, currentPage = 10) }
        assertEquals(10, launch.page)
    }
}
