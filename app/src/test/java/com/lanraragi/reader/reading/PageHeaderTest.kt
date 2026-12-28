package com.lanraragi.reader.reading

import java.io.ByteArrayInputStream
import org.junit.Assert.*
import org.junit.Test

class PageHeaderTest {
    private fun bytes(hex: String) = hex.replace(" ", "").chunked(2).map { it.toInt(16).toByte() }.toByteArray()
    private val start = "ffd8 ffe1 0022 457869660000 "
    private val scan = "ffc0 000b 08 1000 0200 01 011100 ffda 0008 01 0100 003f00"
    private val little = "4949 2a00 08000000 0100 1201 0300 01000000 "
    private val big = "4d4d 002a 00000008 0001 0112 0003 00000001 "

    @Test
    fun displayAxesFollowExifExactlyOnce() {
        for (orientation in 1..8) {
            val expected = if (orientation <= 4) BodyPage(9, 512, 4096) else BodyPage(9, 4096, 512)
            for (exif in listOf(little + "0$orientation" + "00", big + "000$orientation")) {
                val data = bytes(start + exif + "0000 00000000 " + scan)
                assertEquals(expected, PageHeader.read(9, data.inputStream()))
                assertNull(PageHeader.read(9, data.copyOf(30).inputStream()))
            }
        }
        assertEquals(BodyPage(9, 512, 4096), PageHeader.read(9, bytes("ffd8" + scan).inputStream()))
        assertNull(PageHeader.read(9, bytes(start + little + "0900 0000 00000000 " + scan).inputStream()))
        assertNull(PageHeader.read(9, bytes(start + little.replace("08000000", "ffffffff") + "0100000000000000" + scan).inputStream()))
    }

    @Test
    fun largeMetadataNeverCausesAReadBeyondBudget() {
        val data = bytes("ffd8 ffe2 ffff") + ByteArray(65533) + bytes(scan)
        val input = ByteArrayInputStream(data)
        assertNull(PageHeader.read(0, input))
        assertTrue(data.size - input.available() <= 32768)
    }

    private fun png(dimensions: String): ByteArray {
        val ihdr = bytes("49484452 " + dimensions + "0806000000")
        val crc = java.util.zip.CRC32().apply { update(ihdr) }.value.toInt()
        return bytes("89504e470d0a1a0a 0000000d") + ihdr +
            java.nio.ByteBuffer.allocate(4).putInt(crc).array() + bytes("00003000 49444154")
    }

    @Test
    fun structuralHeadersAreEnoughAndShorterPrefixesAreRejected() {
        val headers = listOf(
            png("00000200 00001000"),
            bytes("474946383961 0002 0010 000000"),
            bytes("424d 36008000 00000000 36000000 28000000 00020000 00f0ffff 0100 1800") + ByteArray(24),
            bytes("52494646 30000000 57454250 56503858 0a000000 00000000 ff0100 ff0f00"),
            bytes("52494646 30000000 57454250 5650384c 24000000 2f ffc1ff03"),
            bytes("52494646 30000000 57454250 56503820 24000000 1000009d012a 0002 0010"),
        )
        for ((i, data) in headers.withIndex()) {
            assertEquals("fixture $i", BodyPage(2, 512, 4096), PageHeader.read(2, data.inputStream()))
            for (n in data.indices) assertNull("fixture $i at $n", PageHeader.read(2, data.copyOf(n).inputStream()))
        }
    }

    @Test
    fun malformedDimensionsAndUnresolvedWebpOrientationAreNotEvidence() {
        assertNull(PageHeader.read(2, png("00000000 00001000").inputStream()))
        val damaged = png("00000200 00001000").also { it[17] = 6 }
        assertNull(PageHeader.read(2, damaged.inputStream()))
        val webpExif = bytes("52494646 30000000 57454250 56503858 0a000000 08000000 ff0100 ff0f00")
        assertNull(PageHeader.read(2, webpExif.inputStream()))
        assertNull(PageHeader.read(2, bytes("474946383961 0000 0000 000000").inputStream()))
    }

    @Test
    fun jpegMarkerPaddingIsBounded() {
        assertEquals(BodyPage(1, 512, 4096), PageHeader.read(1, bytes("ffd8 ffff" + scan).inputStream()))
        assertNull(PageHeader.read(1, (bytes("ffd8") + ByteArray(32768) { -1 }).inputStream()))
    }

    @Test
    fun contradictoryOrientationsAndImpossibleBitmapHeadersAreRejected() {
        val exif = little.replace("0100 1201", "0200 1201") +
            "0100 0000 1201 0300 01000000 0600 0000 00000000"
        assertNull(PageHeader.read(0, bytes(start.replace("0022", "002e") + exif + scan).inputStream()))
        val bmp = "424d 36008000 00000000 36000000 28000000 00020000 00f0ffff 0100 1800"
        for (bad in listOf(bmp.replace("36008000", "10000000"), bmp.replace("1800", "ffff"))) {
            assertNull(PageHeader.read(0, (bytes(bad) + ByteArray(24)).inputStream()))
        }
    }
}
