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

    // sizeOf (audit 2026-12-18 L-G10). These archives have no download
    // directory, so a real measurement is 0 and anything else came from the cache.

    @Test
    fun sizeOf_aFinishedDownload_isMeasuredOnceThenServedFromTheCache() = runTest {
        val arcid = "usage_finished"
        try {
            val target = DownloadStorageUsage.Target(arcid, rootUri = null, finished = true)

            assertEquals(0L, DownloadStorageUsage.sizeOf(target))
            assertEquals("the measurement was kept", 0L, DownloadSizeCache.get(arcid))

            DownloadSizeCache.put(arcid, 4_096L)
            assertEquals(4_096L, DownloadStorageUsage.sizeOf(target))
        } finally {
            DownloadSizeCache.invalidate(arcid)
        }
    }

    @Test
    fun sizeOf_anUnfinishedDownload_isMeasuredEveryTime_andNeverCached() = runTest {
        val arcid = "usage_growing"
        try {
            // A size from when it was last finished: it is growing again, so that is stale.
            DownloadSizeCache.put(arcid, 4_096L)
            val target = DownloadStorageUsage.Target(arcid, rootUri = null, finished = false)

            assertEquals(0L, DownloadStorageUsage.sizeOf(target))
            assertEquals("measuring does not touch the cache", 4_096L, DownloadSizeCache.get(arcid))
        } finally {
            DownloadSizeCache.invalidate(arcid)
        }
    }

    @Test
    fun total_sumsEveryTarget() = runTest {
        val targets = listOf(
            DownloadStorageUsage.Target("a", null, finished = true),
            DownloadStorageUsage.Target("b", null, finished = false),
        )
        val sizes = mapOf("a" to 100L, "b" to 2_000L)

        assertEquals(2_100L, DownloadStorageUsage.total(targets) { sizes.getValue(it.arcid) })
    }

    @Test
    fun total_ofEmptyListIsZero() = runTest {
        assertEquals(0L, DownloadStorageUsage.total(emptyList()) { error("not called") })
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
