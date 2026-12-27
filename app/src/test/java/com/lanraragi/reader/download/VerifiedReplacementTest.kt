package com.lanraragi.reader.download

import java.io.IOException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VerifiedReplacementTest {
    @get:Rule val dir = TemporaryFolder()
    private fun original() = dir.newFile("0001.jpg").apply {
        writeText("original")
        DownloadPageRepair.mark(this)
    }

    @Test
    fun invalidDownloadOrChangedOrderNeverDestroysOriginal() = runBlocking {
        val target = original()
        val before = target.readBytes()
        for (valid in listOf(true, false)) {
            val saved = VerifiedReplacement.replace(target, { it.writeText("bad") }, { valid }, { !valid })
            assertFalse(saved)
            assertArrayEquals(before, target.readBytes())
            assertTrue(DownloadPageRepair.isMarked(target))
        }
        assertTrue(dir.root.listFiles()!!.none { it.extension == "tmp" })
    }

    @Test
    fun competingWriterWinsAndDiskFailureLeavesNoTemp() = runBlocking {
        val target = original()
        val saved = VerifiedReplacement.replace(target, {
            it.writeText("candidate")
            target.writeText("reader")
        }, { true }, { true })
        assertFalse(saved)
        assertArrayEquals("reader".toByteArray(), target.readBytes())
        try {
            VerifiedReplacement.replace(target, { throw IOException("Storage full") }, { true }, { true })
            org.junit.Assert.fail()
        } catch (_: IOException) {
            assertArrayEquals("reader".toByteArray(), target.readBytes())
        }
        assertTrue(dir.root.listFiles()!!.none { it.extension == "tmp" })
    }

    @Test
    fun onlyApprovedAtomicReplacementClearsTheMarker() = runBlocking {
        val target = original()
        val saved = VerifiedReplacement.replace(target, { it.writeText("replacement") }, { true }, { true })
        assertTrue(saved)
        assertArrayEquals("replacement".toByteArray(), target.readBytes())
        assertFalse(DownloadPageRepair.isMarked(target))
    }
}
