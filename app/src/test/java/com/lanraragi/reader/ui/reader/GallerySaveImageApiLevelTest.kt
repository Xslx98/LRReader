package com.lanraragi.reader.ui.reader

import android.content.Intent
import android.provider.MediaStore
import androidx.activity.ComponentActivity
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityOptionsCompat
import com.lanraragi.reader.storage.StorageFile
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.reading.GalleryProvider2
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

/**
 * Audit 2026-10-06d STAB-11: "Save" inserted into the MediaStore volume
 * `external_primary` (API 29, baselined as InlinedApi) with RELATIVE_PATH
 * (API 29) and no WRITE_EXTERNAL_STORAGE, so on Android 9 it always failed.
 * There it now opens the "Save to" picker; from API 29 it keeps the
 * MediaStore save.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class GallerySaveImageApiLevelTest {

    private lateinit var controller: ActivityController<ComponentActivity>
    private lateinit var activity: ComponentActivity
    private val launcher = RecordingLauncher()

    @Before
    fun setUp() {
        ShadowToast.reset()
        controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity = controller.get()
    }

    @After
    fun tearDown() {
        controller.close()
    }

    @Test(timeout = 20_000)
    @Config(sdk = [28])
    fun android9_saveOpensThePicker() {
        operations().saveImage(0)

        awaitUntil(message = "picker not launched") { launcher.launched.isNotEmpty() }
        assertEquals(Intent.ACTION_CREATE_DOCUMENT, launcher.launched.single().action)
    }

    @Test(timeout = 20_000)
    @Config(sdk = [29])
    fun android10_saveUsesTheMediaStore() {
        operations().saveImage(0)

        awaitUntil(message = "save did not finish") { ShadowToast.getLatestToast() != null }
        assertEquals("Image saved to Pictures/LRReader/archive_page_0", ShadowToast.getTextOfLatestToast())
        val insert = shadowOf(activity.contentResolver).insertStatements.single()
        assertEquals(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), insert.uri)
        assertEquals("archive_page_0", insert.contentValues.getAsString(MediaStore.Images.Media.DISPLAY_NAME))
        assertEquals("Pictures/LRReader", insert.contentValues.getAsString(MediaStore.Images.Media.RELATIVE_PATH))
        assertEquals("image/jpeg", insert.contentValues.getAsString(MediaStore.Images.Media.MIME_TYPE))
        assertTrue("no picker from API 29", launcher.launched.isEmpty())
    }

    @Test(timeout = 20_000)
    @Config(sdk = [29])
    fun android10_aPageThatCannotBeWrittenSaysSoAndAddsNothingToTheGallery() {
        operations(OnePageProvider(writable = false)).saveImage(0)

        awaitUntil(message = "save did not finish") { ShadowToast.getLatestToast() != null }
        assertEquals("Can't save image", ShadowToast.getTextOfLatestToast())
        assertTrue(shadowOf(activity.contentResolver).insertStatements.isEmpty())
    }

    private fun operations(provider: GalleryProvider2 = OnePageProvider()) = GalleryImageOperations(activity).apply {
        galleryProvider = provider
        saveToLauncher = launcher
    }

    private class RecordingLauncher : ActivityResultLauncher<Intent>() {
        val launched = java.util.concurrent.CopyOnWriteArrayList<Intent>()

        override fun launch(input: Intent, options: ActivityOptionsCompat?) {
            launched.add(input)
        }

        override fun unregister() = Unit

        override val contract: ActivityResultContract<Intent, *>
            get() = ActivityResultContracts.StartActivityForResult()
    }

    /** One page whose save writes a small file. */
    private class OnePageProvider(private val writable: Boolean = true) : GalleryProvider2() {
        override fun onRequest(index: Int) = Unit
        override fun onForceRequest(index: Int) = Unit
        override fun onCancelRequest(index: Int) = Unit
        override fun getImageFilename(index: Int): String = "page_$index"
        override fun save(index: Int, file: StorageFile): Boolean = false
        override fun save(index: Int, dir: StorageFile, filename: String): StorageFile? {
            if (!writable) return null
            val file = dir.createFile("$filename.jpg") ?: return null
            file.openOutputStream().use { it.write(byteArrayOf(1, 2, 3)) }
            return file
        }
    }
}
