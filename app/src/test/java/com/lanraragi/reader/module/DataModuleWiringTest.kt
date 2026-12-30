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
        com.lanraragi.reader.ServiceRegistry.initializeForTest(data = module)
        try {
            val key = com.lanraragi.reader.dao.BookKey(owner, false, "book")
            val edit = mapOf("reading_direction" to 2)
            assertTrue(module.bookPreferences.edit(key, edit))
            org.junit.Assert.assertEquals(edit, module.bookPreferences.read(key))
            org.junit.Assert.assertSame(module.bookPreferences, module.bookPreferences)
            org.junit.Assert.assertSame(module.profileRepository, module.profileRepository)
            org.junit.Assert.assertSame(module.downloadDbRepository, module.downloadDbRepository)
            org.junit.Assert.assertSame(module.historyRepository, module.historyRepository)
            val directions = requireNotNull(module.readingDirections)
            org.junit.Assert.assertSame(directions, module.readingDirections)
            val paths = arrayOf("page")
            val origin = profile.url
            val cache = com.lanraragi.reader.client.api.LrrFileListCache
            cache.put(origin, cache.scope(key.book, owner, 0), paths)
            val request = com.lanraragi.reader.reading.DirectionRequest(key, 1, origin, null, null)
            val source = com.lanraragi.reader.reading.DirectionInputs.remote(key, origin, 0, paths)
            val lease = directions.store.begin(source)
            assertTrue(directions.store.publish(lease, listOf(com.lanraragi.reader.reading.BodyPage(0, 100, 1000))))
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { directions.store.read(source, paths) }
            org.junit.Assert.assertNotNull(directions.store.trusted(request))
            module.clearCache()
            org.junit.Assert.assertNull(directions.store.trusted(request))
            module.clearArchiveDetailCache()
            org.junit.Assert.assertEquals(edit, module.bookPreferences.read(key))
        } finally {
            com.lanraragi.reader.ServiceRegistry.initializeForTest()
            db.miscDao().deleteServerProfile(profile.copy(id = owner))
        }
    }

    @Test
    fun `downloads reach the real reader, not a test no-op`() {
        val hooks = DataModule(ApplicationProvider.getApplicationContext()).downloadReadingHooks
        assertTrue(hooks.javaClass.name, hooks is ReadingDownloadHooks)
    }
}
