package com.lanraragi.reader.backup

import android.net.Uri
import com.lanraragi.reader.backup.BackupMerge.Relink
import com.lanraragi.reader.download.DownloadDirMarker
import com.lanraragi.reader.storage.StorageFile
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * [DownloadRelinker.onDisk], the relinker a restore really uses: it finds the
 * downloads still on disk by the marker file in each download directory
 * (ruling R18). The merge that uses the index is BackupRoundTripTest's.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class DownloadRelinkerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private fun rootUri(root: File): String = Uri.fromFile(root).toString()

    private fun downloadDir(root: File, name: String, arcid: String?) {
        val dir = File(root, name).apply { mkdirs() }
        File(dir, "0001.jpg").writeBytes(ByteArray(4))
        if (arcid != null) DownloadDirMarker.write(StorageFile(dir), DownloadDirMarker(arcid = arcid, serverProfileId = 1L))
    }

    @Test
    fun theIndex_namesEachMarkedDirectory_andNothingElse() {
        val root = tmp.newFolder("downloads")
        downloadDir(root, "Volume 1", arcid = "a1")
        downloadDir(root, "Volume 2", arcid = "a2")
        downloadDir(root, "No marker", arcid = null)
        // A hidden directory is the app's own (thumbnails, a half-moved download), never a download.
        downloadDir(root, ".staging", arcid = "hidden")
        File(root, "stray.txt").writeText("x")

        val index = DownloadRelinker.onDisk().index(listOf(rootUri(root)))

        assertEquals(
            mapOf("a1" to Relink(rootUri(root), "Volume 1"), "a2" to Relink(rootUri(root), "Volume 2")),
            index,
        )
    }

    @Test
    fun anArchiveInTwoRoots_isLinkedToTheFirstRoot_andAMissingRootIsSkipped() {
        val current = tmp.newFolder("current")
        val old = tmp.newFolder("old")
        downloadDir(current, "Here", arcid = "a1")
        downloadDir(old, "Also here", arcid = "a1")
        downloadDir(old, "Only old", arcid = "a2")
        val gone = rootUri(File(tmp.root, "unmounted"))

        val index = DownloadRelinker.onDisk().index(listOf(gone, rootUri(current), rootUri(old), "content://tree/not-a-file"))

        assertEquals(
            mapOf("a1" to Relink(rootUri(current), "Here"), "a2" to Relink(rootUri(old), "Only old")),
            index,
        )
    }
}
