package com.lanraragi.reader.download

import com.lanraragi.reader.dao.DownloadInfo
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Tests for [DownloadStorageUsage]: the directory walk and the per-list total. */
class DownloadStorageUsageTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun info(id: String) = DownloadInfo().apply { arcid = id }

    private fun File.withBytes(n: Int) = apply {
        parentFile?.mkdirs()
        writeBytes(ByteArray(n))
    }

    @Test
    fun directorySize_sumsFilesInNestedFolders() {
        val dir = tmp.newFolder("archive")
        File(dir, "00001.jpg").withBytes(1000)
        File(dir, "00002.png").withBytes(234)
        File(dir, "sub/.thumb").withBytes(66)

        assertEquals(1300L, DownloadStorageUsage.directorySize(dir))
    }

    @Test
    fun directorySize_isZeroForMissingDirOrPlainFile() {
        assertEquals(0L, DownloadStorageUsage.directorySize(File(tmp.root, "gone")))
        val file = File(tmp.root, "file.bin").withBytes(10)
        assertEquals(0L, DownloadStorageUsage.directorySize(file))
    }

    @Test
    fun total_addsEachArcidOnceAndIgnoresNegativeSizes() = runTest {
        val sizes = mapOf("a" to 100L, "b" to 2_000L, "c" to -1L)
        val measured = mutableListOf<String>()

        val total = DownloadStorageUsage.total(
            listOf(info("a"), info("b"), info("a"), info("c")),
        ) { measured += it.arcid; sizes.getValue(it.arcid) }

        assertEquals(2_100L, total)
        assertEquals(listOf("a", "b", "c"), measured)
    }

    @Test
    fun total_ofEmptyListIsZero() = runTest {
        assertEquals(0L, DownloadStorageUsage.total(emptyList()) { error("not called") })
    }
}
