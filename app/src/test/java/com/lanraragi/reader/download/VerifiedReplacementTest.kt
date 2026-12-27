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
    fun lateReaderWriteCannotOverwriteRepairedPage() = runBlocking {
        val target = dir.root.resolve("0002.png")
        val before = VerifiedReplacement.stamp(target)
        val tmp = dir.newFile("reader.tmp").apply { writeText("old") }
        assertTrue(VerifiedReplacement.replace(target, { it.writeText("new") }, { true }, { true }))
        assertFalse(VerifiedReplacement.publish(tmp, target, before))
        assertArrayEquals("new".toByteArray(), target.readBytes())
    }

    @Test
    fun onlyRootMayBeAliased() = runBlocking {
        val root = dir.newFolder("downloads")
        val book = java.io.File(root, "book").apply { mkdir() }
        val alias = if (java.io.File.separatorChar == '/') {
            java.nio.file.Files.createSymbolicLink(dir.root.resolve("alias").toPath(), root.toPath()).toFile()
        } else root.resolve("book/..")
        suspend fun replace(folder: java.io.File) = VerifiedReplacement.replace(
            folder.resolve("0001.jpg"), { it.writeText("page") }, { true }, { true },
        )
        assertTrue(replace(alias.resolve("book")))
        if (java.io.File.separatorChar == '/') {
            val unsafe = java.nio.file.Files.createSymbolicLink(root.resolve("unsafe").toPath(), book.toPath())
            assertFalse(replace(unsafe.toFile()))
        }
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
    fun fullDiskAfterPartialWriteKeepsDamagedPageMarkedForRetry() = runBlocking {
        val target = original()
        val before = target.readBytes()
        val full = IOException("ENOSPC (No space left on device)")
        try {
            VerifiedReplacement.replace(
                target,
                { it.writeText("partial"); throw full },
                { error("Incomplete data reached validation") },
                { error("Incomplete data reached publication") },
            )
            org.junit.Assert.fail("Expected storage failure")
        } catch (failure: IOException) {
            org.junit.Assert.assertSame(full, failure)
        }
        assertArrayEquals(before, target.readBytes())
        assertTrue(DownloadPageRepair.isMarked(target))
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
