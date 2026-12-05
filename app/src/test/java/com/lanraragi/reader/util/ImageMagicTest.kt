package com.lanraragi.reader.util

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * [ImageMagic]: the one magic-byte check the download worker (in-stream and
 * on resume), the reader and the page caches share.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ImageMagicTest {

    @get:Rule val tmp = TemporaryFolder()

    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }

    private fun padded(head: ByteArray) = head + ByteArray(32)

    private fun ftyp(brand: String) = bytes(0, 0, 0, 0x18) + "ftyp$brand".toByteArray() + ByteArray(32)

    private fun detect(header: ByteArray) = ImageMagic.detect(header, minOf(header.size, ImageMagic.HEADER_BYTES))

    @Test
    fun `each magic names its format`() {
        assertEquals(ImageFormat.JPEG, detect(padded(bytes(0xFF, 0xD8, 0xFF, 0xE0))))
        assertEquals(ImageFormat.PNG, detect(padded(bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A))))
        assertEquals(ImageFormat.GIF, detect(padded("GIF89a".toByteArray())))
        assertEquals(ImageFormat.WEBP, detect(padded("RIFF".toByteArray() + bytes(0, 0, 0, 0) + "WEBP".toByteArray())))
        assertEquals(ImageFormat.BMP, detect(padded(bytes(0x42, 0x4D, 0, 0))))
        assertEquals(ImageFormat.JXL, detect(padded(bytes(0xFF, 0x0A, 0, 0))))
        assertEquals(
            ImageFormat.JXL,
            detect(padded(bytes(0, 0, 0, 0x0C) + "JXL ".toByteArray() + bytes(0x0D, 0x0A, 0x87, 0x0A))),
        )
    }

    @Test
    fun `an ISO-BMFF box is AVIF for the AV1 brands and HEIF for the other decodable ones`() {
        assertEquals(ImageFormat.AVIF, detect(ftyp("avif")))
        assertEquals(ImageFormat.AVIF, detect(ftyp("avis")))
        for (brand in listOf("heic", "heix", "hevc", "hevx", "heim", "heis", "hevm", "hevs", "mif1", "msf1")) {
            assertEquals(brand, ImageFormat.HEIF, detect(ftyp(brand)))
        }
    }

    @Test
    fun `an ISO-BMFF box of another brand is no image`() {
        assertNull(detect(ftyp("isom"))) // MP4 video
        assertNull(detect(ftyp("qt  ")))
    }

    @Test
    fun `text, an HTML error page and too few bytes are no image`() {
        assertNull(detect("<!DOCTYPE html><html>".toByteArray()))
        assertNull(detect("{\"error\":\"no\"}  ".toByteArray()))
        assertNull(ImageMagic.detect(bytes(0xFF, 0xD8, 0xFF), 3))
        assertNull(ImageMagic.detect(ByteArray(16), -1)) // empty stream
        // RIFF without the WEBP fourcc (e.g. a WAV file)
        assertNull(detect(padded("RIFF".toByteArray() + bytes(0, 0, 0, 0) + "WAVE".toByteArray())))
    }

    @Test
    fun `formats needing 12 bytes are not named from fewer`() {
        val webp = "RIFF".toByteArray() + bytes(0, 0, 0, 0) + "WEBP".toByteArray()
        assertNull(ImageMagic.detect(webp, 11))
        assertNull(ImageMagic.detect(ftyp("avif"), 11))
    }

    @Test
    fun `a file is read from its start`() {
        fun file(content: ByteArray) = File(tmp.root, "page").apply { writeBytes(content) }
        assertEquals(ImageFormat.HEIF, ImageMagic.detect(file(ftyp("heic"))))
        assertTrue(ImageMagic.isImage(file(padded(bytes(0x89, 0x50, 0x4E, 0x47)))))
        assertFalse(ImageMagic.isImage(file("not an image at all".toByteArray())))
        assertFalse(ImageMagic.isImage(file(bytes(0xFF, 0xD8, 0xFF)))) // shorter than 4 bytes
        assertFalse(ImageMagic.isImage(File(tmp.root, "missing")))
    }

    @Test
    fun `the page extensions are the decodable formats and leave JPEG XL out`() {
        val extensions = ImageMagic.SUPPORTED_IMAGE_EXTENSIONS.toSet()
        assertEquals(
            setOf(".jpg", ".jpeg", ".png", ".gif", ".webp", ".bmp", ".avif", ".heif", ".heic"),
            extensions,
        )
    }
}
