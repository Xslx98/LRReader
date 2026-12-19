package com.lanraragi.reader.storage

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * [NoMediaFiles]: the `.nomedia` marker that keeps downloaded pages out of
 * the phone's gallery apps, added and removed with the user's setting.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class NoMediaFilesTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun `ensure hides the directory from the media scanner, once`() {
        val dir = tmp.newFolder("downloads")
        File(dir, "page-1.jpg").writeBytes(byteArrayOf(1))

        NoMediaFiles.ensure(StorageFile(dir))
        NoMediaFiles.ensure(StorageFile(dir))

        assertTrue(File(dir, ".nomedia").isFile)
        assertEquals(listOf(".nomedia", "page-1.jpg"), dir.list()!!.sorted())
    }

    @Test
    fun `remove shows the directory again and leaves the pages`() {
        val dir = tmp.newFolder("downloads")
        File(dir, "page-1.jpg").writeBytes(byteArrayOf(1))
        NoMediaFiles.ensure(StorageFile(dir))

        NoMediaFiles.remove(StorageFile(dir))
        NoMediaFiles.remove(StorageFile(dir))

        assertFalse(File(dir, ".nomedia").exists())
        assertTrue(File(dir, "page-1.jpg").isFile)
    }

    @Test
    fun `remove leaves a directory named like the marker alone`() {
        val dir = tmp.newFolder("downloads")
        File(dir, ".nomedia").mkdir()

        NoMediaFiles.remove(StorageFile(dir))

        assertTrue(File(dir, ".nomedia").isDirectory)
    }
}
