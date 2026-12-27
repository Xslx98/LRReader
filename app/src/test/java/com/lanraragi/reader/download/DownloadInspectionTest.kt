package com.lanraragi.reader.download

import java.io.File
import com.lanraragi.reader.util.ImageMagic
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DownloadInspectionTest {
    @get:Rule val dir = TemporaryFolder()
    private val marker = DownloadDirMarker(arcid = "book", serverProfileId = 1, pagecount = 4)
    private val bytes = ByteArray(ImageMagic.MIN_IMAGE_SIZE.toInt()).also {
        it[0] = -1; it[1] = -40; it[2] = -1; it[3] = -32
    }
    private fun page(name: String) = dir.newFile(name).apply { writeBytes(bytes) }

    @Test
    fun markerAloneDoesNotAuthorizeReplacement() {
        val marked = page("0001.jpg")
        DownloadPageRepair.mark(marked)
        assertFalse(Damage.MARKED.repairable)
        assertEquals(Damage.DECODE, DownloadInspection.inspect(marked) { Damage.DECODE })
        assertEquals(Damage.MARKED, DownloadInspection.inspect(marked) { null })
    }

    @Test
    fun missingAndCorruptPagesAreSeparateFromUnknownAndDuplicateCandidates() {
        page("0001.jpg")
        page("0002.jpg").writeBytes(byteArrayOf())
        page("0003.jpg")
        page("0003.png")
        page("0004.jpg.tmp")
        val issues = DownloadInspection.scan(dir.root, marker, "book", 1, 4)
        assertEquals(mapOf(2 to Damage.EMPTY, 3 to Damage.AMBIGUOUS, 4 to Damage.MISSING), issues)
        assertFalse(Damage.AMBIGUOUS.repairable)
        assertTrue(Damage.MISSING.repairable)
        assertEquals(mapOf(0 to Damage.IDENTITY), DownloadInspection.scan(dir.root, marker, "book", 2, 4))
        assertEquals(mapOf(0 to Damage.IDENTITY), DownloadInspection.scan(dir.root, marker, "book", 1, 0))
    }

    @Test
    fun deepInspectionRefusesHugePagesWithoutClaimingDamage() {
        for (i in 1..4) page("000$i.jpg")
        val marked = File(dir.root, "0001.jpg")
        DownloadPageRepair.mark(marked)
        val issues = DownloadInspection.scan(dir.root, marker, "book", 1, 4, decode = {
            when (it.name) {
                "0002.jpg" -> Damage.DECODE
                "0003.jpg" -> Damage.BUDGET
                else -> null
            }
        })
        assertEquals(mapOf(1 to Damage.MARKED, 2 to Damage.DECODE, 3 to Damage.BUDGET), issues)
        assertFalse(Damage.BUDGET.repairable)
        assertTrue(DownloadPageRepair.isMarked(marked))
        assertArrayEquals(bytes, marked.readBytes())
    }

    @Test
    fun originalOrderEvidenceSurvivesTokenRotationButCannotBeInferredFromOldFiles() {
        val pages = arrayOf("page?path=one.jpg&token=abc", "page?path=two.jpg&token=def")
        val order = PageOrder.fingerprint(pages)
        assertNotNull(order)
        assertNotEquals(order, PageOrder.fingerprint(pages.reversedArray()))
        assertEquals(order, PageOrder.fingerprint(pages.map { it.substringBefore("&") }.toTypedArray()))
        assertNull(PageOrder.fingerprint(arrayOf("page?token=a", "page?token=b")))
        assertNull(PageOrder.forDownload(dir.root, marker, marker, pages).pageOrder)
        assertEquals(order, PageOrder.forDownload(dir.root, null, marker, pages).pageOrder)
        page("0001.jpg")
        assertNull(PageOrder.forDownload(dir.root, null, marker, pages).pageOrder)
    }
}
