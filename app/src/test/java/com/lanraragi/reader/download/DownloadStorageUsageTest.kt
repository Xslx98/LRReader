package com.lanraragi.reader.download

import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Tests for [DownloadStorageUsage]: the directory walk, the main-thread snapshot and the total. */
class DownloadStorageUsageTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun info(id: String) = DownloadInfo().apply { arcid = id }

    private fun File.withBytes(n: Int) = apply {
        parentFile?.mkdirs()
        writeBytes(ByteArray(n))
    }

    @Test
    fun directorySize_sumsFilesInNestedFolders() = runTest {
        val dir = tmp.newFolder("archive")
        File(dir, "00001.jpg").withBytes(1000)
        File(dir, "00002.png").withBytes(234)
        File(dir, "sub/.thumb").withBytes(66)

        assertEquals(1300L, DownloadStorageUsage.directorySize(dir))
    }

    @Test
    fun directorySize_isUnknownForMissingDirOrPlainFile() = runTest {
        assertEquals(null, DownloadStorageUsage.directorySize(File(tmp.root, "gone")))
        val file = File(tmp.root, "file.bin").withBytes(10)
        assertEquals(null, DownloadStorageUsage.directorySize(file))
    }

    @Test
    fun snapshot_keepsOneTargetPerArcidWithRootAndFinishedFlag() {
        val rows = listOf(
            info("a").apply { state = DownloadState.FINISH; downloadRootUri = "file:///old" },
            info("b").apply { state = DownloadState.DOWNLOAD },
            info("a").apply { state = DownloadState.FAILED },
        )

        assertEquals(
            listOf(
                DownloadStorageUsage.Target("a", "file:///old", finished = true),
                DownloadStorageUsage.Target("b", null, finished = false),
            ),
            DownloadStorageUsage.snapshot(rows),
        )
    }

    @Test
    fun missingDirectoryIsUnknownEvenForFinishedRows() = runTest {
        for (finished in listOf(false, true)) {
            assertEquals(null, DownloadStorageUsage.sizeOf(DownloadStorageUsage.Target("missing", null, finished)))
        }
    }

    @Test
    fun subtotalCountsUnknownAndDeduplicatesPhysicalMembers() = runTest {
        val targets = listOf("a", "b", "c", "a").map { DownloadStorageUsage.Target(it, null, true) }
        val total = DownloadStorageUsage.summary(targets) { mapOf("a" to 20L, "b" to 0L)[it.arcid] }
        assertEquals(DownloadStorageUsage.Summary(20, 1), total)
    }

    @Test
    fun total_sumsEveryTarget() = runTest {
        val targets = listOf(
            DownloadStorageUsage.Target("a", null, finished = true),
            DownloadStorageUsage.Target("b", null, finished = false),
        )
        val sizes = mapOf("a" to 100L, "b" to 2_000L)

        assertEquals(2_100L, DownloadStorageUsage.summary(targets) { sizes.getValue(it.arcid) }.bytes)
    }

    @Test
    fun total_ofEmptyListIsZero() = runTest {
        assertEquals(0L, DownloadStorageUsage.summary(emptyList()) { error("not called") }.bytes)
    }

    @Test
    fun measureTriggers_waitsForTheLoadThenFollowsDownloadStateChanges() = runTest {
        val load = MutableStateFlow<DownloadLoadState>(DownloadLoadState.Loading)
        val states = MutableStateFlow(emptyMap<String, DownloadState>())
        val seen = mutableListOf<DownloadLoadState>()
        val job = launch(UnconfinedTestDispatcher(testScheduler)) {
            DownloadStorageUsage.measureTriggers(load, states).toList(seen)
        }

        assertEquals("nothing to measure while the list loads", listOf(DownloadLoadState.Loading), seen)
        load.value = DownloadLoadState.Loaded
        states.value = mapOf("a" to DownloadState.DOWNLOAD)
        states.value = mapOf("a" to DownloadState.FINISH)
        assertEquals(
            "measured after the load and after each state change",
            listOf(DownloadLoadState.Loading, DownloadLoadState.Loaded, DownloadLoadState.Loaded, DownloadLoadState.Loaded),
            seen,
        )
        job.cancel()
    }
}
