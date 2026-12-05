package com.lanraragi.reader.reading

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.client.api.data.LRRTocEntry
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [ReadingDownloadHooks]: the reader keys what downloads report by the
 * download's source profile, and a legacy row (profile 0) by the active one.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReadingDownloadHooksTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val hooks = ReadingDownloadHooks(ctx)
    private val store = ChapterStore.of(ctx)
    private val toc = listOf(LRRTocEntry(1, "One"))

    @Before
    fun setUp() {
        LocalReadingProgress.resetForTest()
        LocalReadingProgress.profileId = { 7L }
        store.removeProfile(7L)
        store.removeProfile(2L)
        ForegroundReading.resetForTest()
    }

    @After
    fun tearDown() {
        store.removeProfile(7L)
        store.removeProfile(2L)
        LocalReadingProgress.resetForTest()
        ForegroundReading.resetForTest()
    }

    @Test
    fun `chapters of a download are kept under its source profile, a legacy row under the active one`() {
        hooks.storeChapters(sourceProfileId = 2L, arcid = "a", toc = toc)
        hooks.storeChapters(sourceProfileId = 0L, arcid = "b", toc = toc)

        assertEquals(toc, store.read(2L, "a"))
        assertEquals(toc, store.read(7L, "b"))
        assertTrue(store.read(7L, "a").isEmpty())
    }

    @Test
    fun `forgetting removed downloads drops only their chapters`() {
        store.update(2L, "a", toc)
        store.update(7L, "b", toc)
        store.update(7L, "c", toc)

        hooks.forgetChapters(listOf(2L to "a", 0L to "b"))

        assertTrue(store.read(2L, "a").isEmpty())
        assertTrue(store.read(7L, "b").isEmpty())
        assertEquals(toc, store.read(7L, "c"))
    }

    @Test
    fun `foreground reading follows the readers on screen`() {
        assertFalse(hooks.isForegroundReading)
        ForegroundReading.enter()
        assertTrue(hooks.isForegroundReading)
        ForegroundReading.exit()
        assertFalse(hooks.isForegroundReading)
    }
}
