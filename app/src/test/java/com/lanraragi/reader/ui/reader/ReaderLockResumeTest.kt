package com.lanraragi.reader.ui.reader

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.Settings
import com.lanraragi.reader.security.AppLockCredentials
import com.lanraragi.reader.settings.AppLockGate
import com.lanraragi.reader.ui.GalleryActivity
import com.lanraragi.reader.ui.MainActivity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The reader behind the app lock: an open of the reader that meets the lock
 * screen comes back after the unlock as the same launch, on the page the
 * reader was showing, or the page that was asked for when it showed none yet.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class ReaderLockResumeTest {

    // An empty credential store before and after each test: no pattern is left set.
    @get:Rule
    val appState = AppStateResetRule()

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        Settings.initialize(context)
        AppLockGate.resetForTesting()
    }

    @After
    fun tearDown() {
        AppLockGate.resetForTesting()
    }

    private fun launch(page: Int?): Intent = Intent(context, GalleryActivity::class.java).apply {
        action = GalleryActivity.ACTION_DIR
        putExtra(GalleryActivity.KEY_FILENAME, "/books/one")
        if (page != null) putExtra(GalleryActivity.KEY_PAGE, page)
    }

    /** Opens the reader while the app is locked and returns what the lock screen will reopen. */
    private fun resumeAfterLockedOpen(launch: Intent): Intent {
        AppLockCredentials.setPattern("0123")
        val reader = Robolectric.buildActivity(GalleryActivity::class.java, launch).create().get()
        assertTrue("the locked reader gives way", reader.isFinishing)
        assertEquals(MainActivity::class.java.name, shadowOf(reader).nextStartedActivity.component?.className)
        return AppLockGate.consumeResumeIntent() ?: throw AssertionError("no resume intent was kept")
    }

    @Test
    fun `a reader opened on a page while locked reopens on that page`() {
        val resume = resumeAfterLockedOpen(launch(page = 4))

        assertEquals(GalleryActivity::class.java.name, resume.component?.className)
        assertEquals(GalleryActivity.ACTION_DIR, resume.action)
        assertEquals("/books/one", resume.getStringExtra(GalleryActivity.KEY_FILENAME))
        assertEquals(4, resume.getIntExtra(GalleryActivity.KEY_PAGE, MISSING))
    }

    /** No page asked for means "where I left off": page 0 would throw the saved progress away. */
    @Test
    fun `a reader opened at the saved progress while locked reopens at the saved progress`() {
        val resume = resumeAfterLockedOpen(launch(page = null))

        assertEquals(-1, resume.getIntExtra(GalleryActivity.KEY_PAGE, MISSING))
    }

    /**
     * The reader's process was killed in the background: the system recreates
     * it from its saved state, and a fresh process is locked.
     */
    @Test
    fun `a reader recreated while locked reopens on the page it had saved`() {
        AppLockCredentials.setPattern("0123")
        val saved = Bundle().apply { putInt(GalleryActivity.KEY_CURRENT_INDEX, 9) }
        val reader = Robolectric.buildActivity(GalleryActivity::class.java, launch(page = 2)).create(saved).get()
        assertTrue(reader.isFinishing)

        val resume = AppLockGate.consumeResumeIntent() ?: throw AssertionError("no resume intent was kept")

        assertEquals("the page read to, not the page first opened", 9, resume.getIntExtra(GalleryActivity.KEY_PAGE, MISSING))
    }

    @Test
    fun `the reopened launch is the original one on the page the reader showed`() {
        val original = launch(page = 2).apply {
            data = Uri.parse("content://books/one")
            putExtra(GalleryActivity.DATA_IN_EVENT, true)
        }

        val resume = ReaderLaunch.resumeIntent(context, original, 7)

        assertEquals(GalleryActivity::class.java.name, resume.component?.className)
        assertEquals(GalleryActivity.ACTION_DIR, resume.action)
        assertEquals(Uri.parse("content://books/one"), resume.data)
        assertEquals("/books/one", resume.getStringExtra(GalleryActivity.KEY_FILENAME))
        assertEquals("the page shown, not the page first asked for", 7, resume.getIntExtra(GalleryActivity.KEY_PAGE, MISSING))
        // The sticky event that carried the launch's data is spent.
        assertFalse(resume.hasExtra(GalleryActivity.DATA_IN_EVENT))
    }

    private companion object {
        const val MISSING = -99
    }
}
