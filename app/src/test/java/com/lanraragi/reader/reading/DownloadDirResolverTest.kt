package com.lanraragi.reader.reading

import com.lanraragi.reader.download.DownloadPageRepair
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * The local-copy checks that route an archive to its download directory
 * instead of network streaming.
 *
 * The download worker saves pages with their source extension and the system
 * decoder reads more than JPEG/PNG/GIF/WebP, so recognition must follow the
 * shared [com.lanraragi.reader.util.ImageMagic.SUPPORTED_IMAGE_EXTENSIONS] whitelist: otherwise a
 * fully downloaded archive (e.g. AVIF pages) is not seen as local and every
 * page is streamed again. An incomplete copy must stream the rest.
 */
class DownloadDirResolverTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /** A fresh directory populated with small files of the given names. */
    private fun dirWith(vararg filenames: String): File {
        val dir = tempFolder.newFolder()
        filenames.forEach { File(dir, it).writeBytes(ByteArray(8)) }
        return dir
    }

    @Test
    fun sharedPhysicalPagesNeedMatchingOwnerIdentityAndCompleteCoverage() {
        val dir = dirWith("00000001.jpg", "00000002.jpg")
        val image = byteArrayOf(-1, -40, -1, -32) + ByteArray(2048)
        dir.listFiles()!!.forEach { it.writeBytes(image) }
        val marker = com.lanraragi.reader.download.DownloadDirMarker(arcid = "book", serverProfileId = 2, pagecount = 2)
        fun valid(id: String, owner: Long, count: Int) =
            com.lanraragi.reader.download.LocalArchiveVerifier.matchesCopy(dir, marker, id, owner, count)
        assertTrue(valid("book", 2, 2))
        File(dir, "00000002.jpg").writeBytes(ByteArray(2048))
        assertFalse(valid("book", 2, 2))
        File(dir, "00000002.jpg").writeBytes(image)
        assertFalse(valid("other", 2, 2))
        assertFalse(valid("book", 1, 2))
        assertFalse(valid("book", 2, 3))
        assertFalse(com.lanraragi.reader.download.LocalArchiveVerifier.matchesCopy(dir, null, "book", 2, 2))
    }

    @Test
    fun `recognises every worker-saved decodable format, case-insensitively`() {
        for (name in listOf(
            "a.jpg", "a.jpeg", "a.png", "a.gif", "a.webp", "a.bmp",
            "0001.avif", "0001.heif", "0001.heic", "0001.PNG",
        )) {
            assertTrue(name, DownloadDirResolver.hasImageFiles(dirWith(name)))
        }
    }

    @Test
    fun `ignores non-image and undecodable files`() {
        assertFalse(DownloadDirResolver.hasImageFiles(dirWith("notes.txt")))
        // JXL has no system decoder on minSdk 28, so it must stay out of the
        // whitelist — listing it would surface undecodable pages.
        assertFalse(DownloadDirResolver.hasImageFiles(dirWith("0001.jxl")))
        assertFalse(DownloadDirResolver.hasImageFiles(tempFolder.newFolder()))
    }

    @Test
    fun `countImageFiles counts only supported image extensions`() {
        val dir = dirWith("0001.jpg", "0002.png", ".nomedia", "0003.tmp")
        assertEquals(2, DownloadDirResolver.countImageFiles(dir))
    }

    @Test
    fun `complete when file count reaches pagecount`() {
        assertTrue(DownloadDirResolver.isLocalCopyComplete(dirWith("0001.jpg", "0002.jpg", "0003.jpg"), 3))
    }

    @Test
    fun `incomplete when files are missing`() {
        assertFalse(DownloadDirResolver.isLocalCopyComplete(dirWith("0001.jpg", "0002.jpg"), 3))
    }

    @Test
    fun `unknown pagecount is treated as complete`() {
        assertTrue(DownloadDirResolver.isLocalCopyComplete(dirWith("0001.jpg"), 0))
    }

    @Test
    fun `a page waiting for its re-download makes the copy incomplete`() {
        val dir = dirWith("0001.jpg", "0002.jpg")
        DownloadPageRepair.mark(File(dir, "0002.jpg"))
        assertFalse(DownloadDirResolver.isLocalCopyComplete(dir, 2))
        assertFalse(DownloadDirResolver.isLocalCopyComplete(dir, 0))
    }
}
