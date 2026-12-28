package com.lanraragi.reader.module

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.reading.ReadingDownloadHooks
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Wiring the production [DataModule] must keep, whatever the test doubles do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DataModuleWiringTest {

    @Test
    fun bookOverridesAreSharedByReaderAndPrewarmWithinOneModule() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val module = DataModule(context)
        val db = com.lanraragi.reader.dao.AppDatabase.getInstance(context)
        val profile = com.lanraragi.reader.dao.ServerProfile(name = "test", url = "https://example.invalid/")
        val owner = db.miscDao().insertServerProfile(profile)
        try {
            val key = com.lanraragi.reader.dao.BookKey(owner, false, "book")
            val edit = mapOf("reading_direction" to 2)
            assertTrue(module.bookPreferences.edit(key, edit))
            org.junit.Assert.assertEquals(edit, module.bookPreferences.read(key))
            org.junit.Assert.assertSame(module.bookPreferences, module.bookPreferences)
            org.junit.Assert.assertSame(module.profileRepository, module.profileRepository)
            org.junit.Assert.assertSame(module.downloadDbRepository, module.downloadDbRepository)
            org.junit.Assert.assertSame(module.historyRepository, module.historyRepository)
            org.junit.Assert.assertNull(module.readingDirections)
            module.clearArchiveDetailCache()
            org.junit.Assert.assertEquals(edit, module.bookPreferences.read(key))
        } finally {
            db.miscDao().deleteServerProfile(profile.copy(id = owner))
        }
    }

    @Test
    fun `downloads reach the real reader, not a test no-op`() {
        val hooks = DataModule(ApplicationProvider.getApplicationContext()).downloadReadingHooks
        assertTrue(hooks.javaClass.name, hooks is ReadingDownloadHooks)
    }
}
