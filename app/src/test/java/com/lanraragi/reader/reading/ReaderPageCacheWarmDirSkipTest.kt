package com.lanraragi.reader.reading

import android.content.Context
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.resetReaderStatics
import com.lanraragi.reader.storage.StorageFile
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

/**
 * Audit 2026-10-06 C18: the open helper's warmDir repeated the detail page's
 * decode of the start page (10-30 MB). warmDir now awaits a running warm for
 * the archive and skips the decode when the slot already holds the page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderPageCacheWarmDirSkipTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val arcid = "c".repeat(40)
    private lateinit var context: Context
    private lateinit var dir: StorageFile

    @Before
    fun setUp() {
        ServiceRegistry.initializeForTest(CoroutineModule())
        Image.screenWidth = 1080
        Image.screenHeight = 1920
        context = ApplicationProvider.getApplicationContext()
        val folder = tmp.newFolder("dl")
        val bitmap = Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888)
        FileOutputStream(File(folder, "0001.png")).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
        dir = StorageFile(folder)
    }

    @After
    fun tearDown() {
        resetReaderStatics()
        runBlocking { ReaderPageCache.consumeDecodedPage(arcid, 0)?.recycle() }
    }

    @Test(timeout = 15_000)
    fun recreatedReaderWaitsForEditsAndDeletionFencesLateChanges() = runBlocking {
        val db = com.lanraragi.reader.inMemoryAppDatabase(context, inlineExecutors = false)
        try {
            val dao = db.miscDao()
            val owner = dao.insertServerProfile(
                com.lanraragi.reader.dao.ServerProfile(name = "Source", url = "https://source.test")
            )
            val key = com.lanraragi.reader.dao.BookKey(owner, true, arcid)
            val prefs = com.lanraragi.reader.dao.BookPreferences(dao)
            val split = com.lanraragi.reader.settings.ReadingSettings.KEY_SPLIT_WIDE_PAGES
            val first = prefs.enqueue(key, mapOf(split to 1))
            val last = prefs.enqueue(key, mapOf(split to 0))
            org.junit.Assert.assertEquals(mapOf(split to 0), prefs.read(key))
            org.junit.Assert.assertTrue(first.await() && last.await())
            assertFalse(prefs.enqueue(key, mapOf(split to 1, "invalid" to 1)).await())
            org.junit.Assert.assertEquals(mapOf(split to 0), prefs.read(key))
            dao.deleteServerProfile(requireNotNull(dao.findProfileById(owner)))
            assertFalse(prefs.enqueue(key, mapOf(split to 1)).await())
            org.junit.Assert.assertTrue(prefs.read(key).isEmpty())
        } finally {
            db.close()
        }
    }

    @Test(timeout = 15_000)
    fun warmUsesSourceArchiveSampling() = runBlocking {
        com.lanraragi.reader.Settings.initialize(context)
        val db = com.lanraragi.reader.inMemoryAppDatabase(context, inlineExecutors = false)
        try {
            val owner = db.miscDao().insertServerProfile(
                com.lanraragi.reader.dao.ServerProfile(name = "Source", url = "https://source.test")
            )
            val preferences = com.lanraragi.reader.dao.BookPreferences(db.miscDao())
            ServiceRegistry.overrideForTest(data = object : com.lanraragi.reader.module.IDataModule by
                com.lanraragi.reader.module.DataModule(context) {
                override val bookPreferences = preferences
            })
            val width = com.lanraragi.framework.lib.glgallery.GalleryView.SCALE_FIT_WIDTH
            preferences.edit(com.lanraragi.reader.dao.BookKey(owner, false, arcid), mapOf("page_scaling" to width))
            ReaderPageCache.warmDir(context, arcid, dir, 0, owner).join()
            val image = requireNotNull(ReaderPageCache.consumeDecodedPage(arcid, 0)) {
                org.robolectric.shadows.ShadowLog.getLogs().takeLast(8).joinToString()
            }
            org.junit.Assert.assertEquals(com.lanraragi.framework.lib.image.PageFit.FIT_WIDTH, image.readerFit)
            val height = com.lanraragi.framework.lib.glgallery.GalleryView.SCALE_FIT_HEIGHT
            ReaderPageCache.storeDecodedSlotForTest(arcid, 0, image)
            preferences.edit(com.lanraragi.reader.dao.BookKey(owner, false, arcid), mapOf("page_scaling" to height))
            ReaderPageCache.warmDir(context, arcid, dir, 0, owner).join()
            val replacement = requireNotNull(ReaderPageCache.consumeDecodedPage(arcid, 0))
            org.junit.Assert.assertEquals(com.lanraragi.framework.lib.image.PageFit.FIT_HEIGHT, replacement.readerFit)
            ReaderPageCache.storeDecodedSlotForTest(arcid, 0, replacement)
            preferences.edit(com.lanraragi.reader.dao.BookKey(owner, false, arcid), mapOf("page_scaling" to width))
            val release = CompletableDeferred<Unit>()
            val previous = launch { release.await() }
            ReaderPageCache.registerActiveWarmupForTest(arcid, previous)
            val rewarm = ReaderPageCache.warmDir(context, arcid, dir, 0, owner)
            launch { release.complete(Unit) }
            val fit = com.lanraragi.framework.lib.image.PageFit.FIT_WIDTH
            val sampling = com.lanraragi.framework.lib.image.ReaderSampling(fit, false)
            val consumed = ReaderPageCache.consumeDecodedPage(arcid, 0, 5_000, sampling)
            rewarm.join()
            org.junit.Assert.assertEquals(fit, consumed?.readerFit)
            consumed?.recycle()
            Unit
        } finally {
            db.close()
        }
    }

    private fun slotImage(): Image = Image.create(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))!!

    @Test(timeout = 15_000)
    fun `warmDir does not decode again when the slot already holds the page`() = runBlocking {
        val warm = slotImage()
        ReaderPageCache.storeDecodedSlotForTest(arcid, 0, warm)

        withTimeout(10_000) { ReaderPageCache.warmDir(context, arcid, dir, 0).join() }

        assertFalse("the slot's decode must not be replaced (and recycled)", warm.isRecycled)
        assertSame(warm, ReaderPageCache.consumeDecodedPage(arcid, 0))
        warm.recycle()
    }

    @Test(timeout = 15_000)
    fun `warmDir waits for the running warm of the archive, then reuses its slot`() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val previous = CoroutineScope(Dispatchers.Default + Job()).launch { release.await() }
        ReaderPageCache.registerActiveWarmupForTest(arcid, previous)

        val second = ReaderPageCache.warmDir(context, arcid, dir, 0)
        assertNull(
            "warmDir must not run while the archive's previous warm is in flight",
            withTimeoutOrNull(1_000) { second.join() },
        )

        // The previous warm fills the slot, then finishes.
        val warm = slotImage()
        ReaderPageCache.storeDecodedSlotForTest(arcid, 0, warm)
        release.complete(Unit)
        withTimeout(10_000) { second.join() }

        assertFalse(warm.isRecycled)
        assertSame(warm, ReaderPageCache.consumeDecodedPage(arcid, 0))
        warm.recycle()
    }

    @Test(timeout = 15_000)
    fun `warmDir still decodes an empty slot`() = runBlocking {
        withTimeout(10_000) { ReaderPageCache.warmDir(context, arcid, dir, 0).join() }
        val decoded = ReaderPageCache.consumeDecodedPage(arcid, 0)
        assertNotNull(decoded)
        decoded!!.recycle()
    }
}
