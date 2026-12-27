package com.lanraragi.reader.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.ArchiveLocalState
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.inMemoryAppDatabase
import com.lanraragi.reader.storage.StorageFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class RedundantDownloadScannerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var repo: DownloadDbRepository
    private lateinit var root: File

    @Before
    fun setUp() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        db = inMemoryAppDatabase(ctx)
        repo = DownloadDbRepository(db.archiveLocalStateDao(), db.downloadDao(), db, Dispatchers.Unconfined)
        root = tmp.newFolder("download")
    }

    @After
    fun tearDown() {
        db.close()
    }

    private suspend fun download(arcid: String, dirname: String) {
        db.archiveLocalStateDao().insertNew(
            ArchiveLocalState(
                arcid = arcid, serverProfileId = 1L, archiveJson = "{}",
                downloadState = DownloadState.FINISH, downloadTime = 1L,
            )
        )
        repo.putDownloadDirname(arcid, dirname)
        File(root, dirname).mkdirs()
    }

    private suspend fun scanNames() = RedundantDownloadScanner(repo).scan(StorageFile(root)).map { it.name }

    @Test
    fun titleNamedDownloadsAreNeverRedundant() = runTest {
        // Regression: the old arcid-prefix match flagged every one of these.
        download("0123456789abcdef", "My Gallery")
        download("fedcba9876543210", "Other (2)")
        assertEquals(emptyList<String>(), scanNames())
    }

    @Test
    fun directoriesWithoutADownloadAreReported() = runTest {
        download("a1", "Kept")
        File(root, "Orphan").mkdirs()
        repo.putDownloadDirname("deleted-keep-files", "Leftover")
        File(root, "Leftover").mkdirs()
        assertEquals(listOf("Leftover", "Orphan"), scanNames())
    }

    @Test
    fun filesAndDotEntriesAreIgnored() = runTest {
        File(root, ".nomedia").writeBytes(ByteArray(0))
        File(root, "loose.jpg").writeBytes(ByteArray(10))
        File(root, ".hidden").mkdirs()
        assertEquals(emptyList<String>(), scanNames())
    }

    @Test
    fun legacyPointerProtectsItsSanitizedNameWithoutWritingDuringLookup() = runTest {
        download("legacy", "Vol1")
        repo.putDownloadDirname("legacy", "Vol:1")
        val allocator = DownloadDirAllocator({ repo }) { StorageFile(root) }
        assertEquals("Vol1", allocator.find("legacy")?.name)
        assertEquals("Vol:1", repo.getDownloadDirname("legacy"))
        assertEquals(emptyList<String>(), scanNames())
        val other = File(root, "Vol2").apply { mkdirs() }
        val scanner = RedundantDownloadScanner(repo)
        val item = scanner.scan(StorageFile(root)).single()
        repo.putDownloadDirname("legacy", "Vol:2")
        assertEquals(null, scanner.deleteIfUnclaimed(item, { StorageFile(root) }) { false })
        assertEquals(true, other.exists())
    }

    @Test
    fun unsupportedVersionAndMalformedUtf8AreNotSelectable() = runTest {
        val dir = StorageFile(File(root, "Newer").apply { mkdirs() })
        check(DownloadDirMarker.write(dir, DownloadDirMarker(version = 2, arcid = "a".repeat(40), serverProfileId = 1)))
        val broken = File(root, "Broken").apply { mkdirs() }
        File(broken, DownloadDirMarker.FILE_NAME).writeBytes(byteArrayOf(0xff.toByte()))
        assertEquals(2, RedundantDownloadScanner(repo).scan(StorageFile(root)).count { it.unreadable })
    }

    @Test
    fun pointerMatchIsCaseInsensitive() = runTest {
        download("a1", "Vol 1")
        File(root, "Vol 1").renameTo(File(root, "VOL 1"))
        assertEquals(emptyList<String>(), scanNames())
    }

    @Test
    fun completePreviewSeparatesUnknownDamagedAndStaleMarkers() = runTest {
        repeat(10) { File(root, "Unknown$it").mkdirs() }
        val stale = StorageFile(File(root, "Stale").apply { mkdirs() })
        check(DownloadDirMarker.write(stale, DownloadDirMarker(arcid = "a".repeat(40), serverProfileId = 3)))
        for (data in listOf("{", "x".repeat(300_000))) {
            val dir = File(root, "Unreadable${data.length}").apply { mkdirs() }
            File(dir, DownloadDirMarker.FILE_NAME).writeText(data)
        }
        val scanner = RedundantDownloadScanner(repo)
        val items = scanner.scan(StorageFile(root))
        assertEquals(13, items.size)
        assertEquals("Stale", items.single { it.suggested }.name)
        assertEquals(2, items.count { it.unreadable })
        for (item in items.filter { it.unreadable }) {
            assertEquals(null, scanner.deleteIfUnclaimed(item, { StorageFile(root) }) { false })
        }
        assertEquals(true, scanner.deleteIfUnclaimed(items.single { it.suggested }, { StorageFile(root) }) { false })
        assertEquals(12, root.listFiles()!!.size)
    }

    @Test
    fun skipsNewPointerNewMarkerDifferentRootAndActiveDownload() = runTest {
        val dir = File(root, "Mine").apply { mkdirs() }
        val page = File(dir, "page.jpg").apply { writeText("keep") }
        val scanner = RedundantDownloadScanner(repo)
        val original = scanner.scan(StorageFile(root)).single()
        assertEquals(null, scanner.deleteIfUnclaimed(original, { StorageFile(tmp.root) }) { false })
        repo.putDownloadDirname("new", dir.name)
        assertEquals(null, scanner.deleteIfUnclaimed(original, { StorageFile(root) }) { false })
        val next = scanner.scan(StorageFile(root)).single()
        assertEquals(null, scanner.deleteIfUnclaimed(next, { StorageFile(root) }) { it == "new" })
        val id = "c".repeat(40)
        check(DownloadDirMarker.write(StorageFile(dir), DownloadDirMarker(arcid = id, serverProfileId = 2)))
        assertEquals(null, scanner.deleteIfUnclaimed(next, { StorageFile(root) }) { false })
        val marked = scanner.scan(StorageFile(root)).single()
        assertEquals(true, marked.suggested)
        download(id, "Renamed")
        assertEquals(null, scanner.deleteIfUnclaimed(marked, { StorageFile(root) }) { false })
        assertEquals("keep", page.readText())
        assertEquals(emptyList<String>(), scanNames())
    }

    @Test
    fun failedPageRemovalKeepsTheMarkerAndReportsFailure() = runTest {
        val folder = File(root, "Partial").apply { mkdirs() }
        val marker = DownloadDirMarker(arcid = "b".repeat(40), serverProfileId = 1)
        check(DownloadDirMarker.write(StorageFile(folder), marker))
        val page = object : File(folder, "locked.jpg") {
            override fun delete() = false
        }
        page.writeText("locked")
        val child = object : File(folder.path) {
            override fun listFiles(): Array<File> = arrayOf(page, File(this, DownloadDirMarker.FILE_NAME))
        }
        val location = StorageFile(object : File(root.path) {
            override fun listFiles(): Array<File> = arrayOf(child)
        })
        val scanner = RedundantDownloadScanner(repo)
        val item = scanner.scan(location).single()
        assertEquals(false, scanner.deleteIfUnclaimed(item, { location }) { false })
        assertEquals(marker, DownloadDirMarker.read(StorageFile(folder)))
    }

    @Test
    fun invalidIdAndRenamedDirectoryAreProtected() = runTest {
        val dir = StorageFile(File(root, "Invalid").apply { mkdirs() })
        check(DownloadDirMarker.write(dir, DownloadDirMarker(arcid = "broken", serverProfileId = 1)))
        val before = File(root, "Before").apply { mkdirs() }
        val scanner = RedundantDownloadScanner(repo)
        val items = scanner.scan(StorageFile(root))
        assertEquals(true, items.single { it.name == "Invalid" }.unreadable)
        val after = File(root, "After")
        check(before.renameTo(after))
        assertEquals(null, scanner.deleteIfUnclaimed(items.single { it.name == "Before" }, { StorageFile(root) }) { false })
        assertEquals(true, after.isDirectory)
    }

    @Test
    fun neverDescendsIntoUnrecognizedTrees() = runTest {
        val nested = File(root, "Unexpected/subdir").apply { mkdirs() }
        val scanner = RedundantDownloadScanner(repo)
        val item = scanner.scan(StorageFile(root)).single()
        assertEquals(null, scanner.deleteIfUnclaimed(item, { StorageFile(root) }) { false })
        assertEquals(true, nested.exists())
    }
}
