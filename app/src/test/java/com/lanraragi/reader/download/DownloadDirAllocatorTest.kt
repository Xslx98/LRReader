package com.lanraragi.reader.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.inMemoryAppDatabase
import com.lanraragi.reader.storage.StorageFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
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
class DownloadDirAllocatorTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var db: AppDatabase
    private lateinit var repo: DownloadDbRepository
    private lateinit var root: File
    private lateinit var allocator: DownloadDirAllocator

    @Before
    fun setUp() {
        val ctx: Context = ApplicationProvider.getApplicationContext()
        db = inMemoryAppDatabase(ctx)
        repo = DownloadDbRepository(db.archiveLocalStateDao(), db.downloadDao(), db, Dispatchers.Unconfined)
        root = tmp.newFolder("download")
        allocator = DownloadDirAllocator({ repo }) { StorageFile(root) }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun find_withoutPointer_returnsNullAndMintsNothing() = runTest {
        assertNull(allocator.find("a1"))
        assertNull(repo.getDownloadDirname("a1"))
        assertTrue(root.list()!!.isEmpty())
    }

    @Test
    fun allocate_createsDirectoryThenPersistsPointer() = runTest {
        val dir = allocator.allocate("a1", "Vol 1")
        assertNotNull(dir)
        assertTrue(File(root, "Vol 1").isDirectory)
        assertEquals("Vol 1", repo.getDownloadDirname("a1"))
        assertEquals(File(root, "Vol 1").absolutePath, allocator.find("a1")!!.uri.path)
    }

    @Test
    fun allocate_isIdempotentForTheSameArcid() = runTest {
        allocator.allocate("a1", "Vol 1")
        allocator.allocate("a1", "Vol 1")
        assertEquals("Vol 1", repo.getDownloadDirname("a1"))
        assertEquals(listOf("Vol 1"), root.list()!!.toList())
    }

    @Test
    fun allocate_avoidsNamesClaimedByOtherPointersEvenWithoutADirectory() = runTest {
        // A pointer whose directory was never created (pre-fix read paths).
        repo.putDownloadDirname("other", "Vol 1")
        allocator.allocate("a1", "Vol 1")
        assertEquals("Vol 1 (2)", repo.getDownloadDirname("a1"))
    }

    @Test
    fun allocate_reservesSanitizedLegacyNamesBeforeTheirFolderExists() = runTest {
        repo.putDownloadDirname("other", "Vol:1")
        allocator.allocate("a1", "Vol1")
        assertEquals("Vol1 (2)", repo.getDownloadDirname("a1"))
    }

    @Test
    fun allocate_treatsClaimedNamesCaseInsensitively() = runTest {
        repo.putDownloadDirname("other", "vol 1")
        allocator.allocate("a1", "Vol 1")
        assertEquals("Vol 1 (2)", repo.getDownloadDirname("a1"))
    }

    @Test
    fun concurrentAllocationsOfTheSameTitleGetDistinctDirectories() = runTest {
        val names = (1..8).map { i ->
            async(Dispatchers.Default) { allocator.allocate("a$i", "Same Title") }
        }.awaitAll().map { it!!.name }
        assertEquals(8, names.toSet().size)
        assertEquals(8, (1..8).mapNotNull { repo.getDownloadDirname("a$it") }.toSet().size)
    }

    @Test
    fun unsafeStoredPointerIsTreatedAsAbsent() = runTest {
        repo.putDownloadDirname("a1", "..")
        assertNull(allocator.find("a1"))
        val dir = allocator.allocate("a1", "Real")
        assertNotEquals(root.parentFile!!.absolutePath, dir!!.uri.path)
        assertEquals("Real", repo.getDownloadDirname("a1"))
    }

    @Test
    fun delete_usesTheCapturedRootNotTheCurrentLocation() = runTest {
        val oldRoot = tmp.newFolder("old-root")
        val a = DownloadDirAllocator({ repo }) { uri -> StorageFile(if (uri == "old") oldRoot else root) }
        a.allocate("x", "Vol 1", rootUriOverride = "old")
        File(oldRoot, "Vol 1/0001.jpg").writeBytes(ByteArray(10))
        // Another archive lives under the same name in the current root.
        File(root, "Vol 1").mkdirs()
        File(root, "Vol 1/0001.jpg").writeBytes(ByteArray(10))

        assertTrue(a.delete("x", rootUriOverride = "old"))

        assertTrue(!File(oldRoot, "Vol 1").exists())
        assertTrue(File(root, "Vol 1/0001.jpg").exists())
        assertNull(repo.getDownloadDirname("x"))
    }

    @Test
    fun delete_refusesUnsafePointersAndKeepsTheRoot() = runTest {
        File(root, "keep.jpg").writeBytes(ByteArray(10))
        repo.putDownloadDirname("x", ".")
        assertTrue(!allocator.delete("x", null))
        repo.putDownloadDirname("x", "..")
        assertTrue(!allocator.delete("x", null))
        assertTrue(File(root, "keep.jpg").exists())
    }

    /**
     * The last line of defence (audit 2026-12-18 L-E7): a pointer whose name
     * is harmless but whose directory is a link out of the download location
     * must not be followed, or the recursive delete empties another folder.
     */
    @Test
    fun delete_refusesADirectoryThatLinksOutOfTheRoot_andLeavesItsTargetAlone() = runTest {
        val outside = tmp.newFolder("outside")
        File(outside, "precious.jpg").writeBytes(ByteArray(10))
        val link = File(root, "Vol 1")
        assumeTrue("this machine cannot create a directory link", linkDirectory(link, outside))
        repo.putDownloadDirname("x", "Vol 1")

        assertTrue(!allocator.delete("x", null))

        assertTrue(File(outside, "precious.jpg").exists())
        assertEquals("the pointer stays: nothing was deleted", "Vol 1", repo.getDownloadDirname("x"))
    }

    /** Makes [link] a directory link to [target]: a symlink, or a junction where Windows refuses symlinks. */
    private fun linkDirectory(link: File, target: File): Boolean {
        val made = runCatching { java.nio.file.Files.createSymbolicLink(link.toPath(), target.toPath()) }.isSuccess ||
            runCatching {
                ProcessBuilder("cmd", "/c", "mklink", "/J", link.absolutePath, target.absolutePath)
                    .redirectErrorStream(true).start().waitFor() == 0
            }.getOrDefault(false)
        // Only a link the allocator's own check can see through is a fair test.
        return made && link.canonicalFile == target.canonicalFile
    }

    @Test
    fun delete_withoutPointer_deletesNothing() = runTest {
        File(root, "Vol 1").mkdirs()
        assertTrue(!allocator.delete("x", null))
        assertTrue(File(root, "Vol 1").exists())
    }
}
