package com.lanraragi.reader.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class PageCacheEvictionTest {
    @get:Rule val folder = TemporaryFolder()
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val stamps = context.getSharedPreferences("page-cache-test", Context.MODE_PRIVATE)

    private fun archive(index: Int, stamp: Boolean = true): File {
        val dir = folder.newFolder("arc$index")
        File(dir, "page_0").writeBytes(ByteArray(10))
        if (stamp) stamps.edit().putLong(dir.name, index.toLong()).apply()
        return dir
    }

    @Test
    fun thousandDirectoriesMeasuredOnceAndListedOnceMoreOnlyToDelete() {
        val dirs = List(1000) { archive(it, stamp = false) }
        val editor = stamps.edit()
        dirs.forEachIndexed { index, dir -> editor.putLong(dir.name, index.toLong()) }
        editor.apply()
        val calls = HashMap<File, Int>()
        val cache = PageCacheEviction(listFiles = { dir ->
            calls[dir] = calls.getOrDefault(dir, 0) + 1
            dir.listFiles()
        })
        val start = System.nanoTime()
        cache.cleanup(folder.root, stamps, 5000)
        println("Reader eviction ns=${System.nanoTime() - start} directory listings=${calls.values.sum()}")
        assertEquals(1501, calls.values.sum())
        assertEquals(dirs.drop(500), dirs.filter(File::exists))
        assertEquals(5000L, folder.root.walk().filter(File::isFile).sumOf(File::length))
        assertEquals(500, stamps.all.size)
    }

    @Test
    fun partialFailureOnlyCreditsDeletedBytesAndRetainsStamp() {
        val first = archive(1)
        val stuck = File(first, "blocked").apply { writeBytes(ByteArray(9)) }
        val second = archive(2)
        val third = archive(3)
        val calls = HashMap<File, Int>()
        PageCacheEviction(
            listFiles = { dir -> calls[dir] = calls.getOrDefault(dir, 0) + 1; dir.listFiles() },
            delete = { it != stuck && it.delete() },
        ).cleanup(folder.root, stamps, 20)
        assertTrue(stuck.exists())
        assertFalse(File(first, "page_0").exists())
        assertFalse(second.exists())
        assertTrue(third.exists())
        assertEquals(19L, folder.root.walk().filter(File::isFile).sumOf(File::length))
        assertEquals(setOf(first.name, third.name), stamps.all.keys)
        assertEquals(listOf(3, 2, 1), listOf(first, second, third).map(calls::get))
    }

    @Test(timeout = 15_000)
    fun requestsDuringOneSweepShareOneTrailingPassAndSkipWriters() {
        val first = archive(1)
        val second = archive(2)
        val entered = CountDownLatch(1)
        val release = CountDownLatch(1)
        val scans = java.util.concurrent.atomic.AtomicInteger()
        val cache = PageCacheEviction(listFiles = { dir ->
            if (dir == folder.root && scans.incrementAndGet() == 1) {
                entered.countDown()
                check(release.await(10, TimeUnit.SECONDS))
            }
            dir.listFiles()
        })
        cache.writing(first) {
            val task = java.util.concurrent.FutureTask { cache.cleanup(folder.root, stamps, 100) }
            kotlin.concurrent.thread { task.run() }
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS))
                repeat(10) { cache.cleanup(folder.root, stamps, it.toLong()) }
            } finally {
                release.countDown()
            }
            task.get(5, TimeUnit.SECONDS)
            assertEquals(2, scans.get())
            assertTrue(first.exists())
            assertFalse(second.exists())
        }
        cache.cleanup(folder.root, stamps, 0)
        assertFalse(first.exists())
    }

    @Test
    fun writeCompletingDuringMeasurementCannotBeEvictedFromTheStaleSnapshot() {
        val first = archive(1)
        val second = archive(2)
        lateinit var cache: PageCacheEviction
        cache = PageCacheEviction(listFiles = { dir ->
            val files = dir.listFiles()
            if (dir == first) {
                cache.writing(first) { File(first, "page_1").writeBytes(ByteArray(10)) }
            }
            files
        })
        cache.cleanup(folder.root, stamps, 10)
        assertTrue(File(first, "page_1").exists())
        assertFalse(second.exists())
        assertTrue(stamps.contains(first.name))
    }

    @Test
    fun sanitizedDirectoryUsesTheSameStampForOpenAndEviction() {
        val hostile = "../untrusted"
        val dir = ReaderPageCache.ensureCacheDir(context, hostile)
        File(dir, "page_0").writeBytes(ByteArray(10))
        val access = context.getSharedPreferences("lrr_cache_access", Context.MODE_PRIVATE)
        assertTrue(access.contains(dir.name))
        assertFalse(access.contains(hostile))
        ReaderPageCache.cleanupOldCaches(context, 0)
        assertFalse(dir.exists())
        assertFalse(access.contains(dir.name))
    }

    @Test
    fun directoryDisappearingAfterMeasurementDoesNotCostAnotherArchive() {
        val first = archive(1)
        val second = archive(2)
        stamps.edit().putLong("alreadyGone", 1L).apply()
        var visits = 0
        val cache = PageCacheEviction(listFiles = { dir ->
            if (dir == first && ++visits == 2) {
                check(File(first, "page_0").delete())
                check(first.delete())
            }
            dir.listFiles()
        })
        cache.cleanup(folder.root, stamps, 10)
        assertTrue(second.exists())
        assertEquals(setOf(second.name), stamps.all.keys)
    }

    @Test
    fun writerRegisteredBeforeSweepCanRestoreAMissingDirectoryWithAStaleStamp() {
        val dir = File(folder.root, "reappears")
        stamps.edit().putLong(dir.name, 1L).apply()
        val cache = PageCacheEviction(listFiles = { root ->
            val snapshot = root.listFiles()
            check(dir.mkdir())
            synchronized(stamps) { stamps.edit().putLong(dir.name, 200L).apply() }
            snapshot
        })
        cache.writing(dir) { cache.cleanup(folder.root, stamps, 0) }
        assertEquals(200L, stamps.getLong(dir.name, -1L))
    }

    @Test
    fun cleanupRecoversAfterTheListingFails() {
        val dir = archive(1)
        var fail = true
        val cache = PageCacheEviction(listFiles = {
            if (fail) error("listing failed")
            it.listFiles()
        })
        org.junit.Assert.assertThrows(IllegalStateException::class.java) { cache.cleanup(folder.root, stamps, 0) }
        fail = false
        cache.cleanup(folder.root, stamps, 0)
        assertFalse(dir.exists())
    }

    @Test
    fun reopenedDirectoryKeepsItsNewStampWhenTheBatchCommits() {
        val first = archive(1)
        val second = archive(2)
        lateinit var cache: PageCacheEviction
        cache = PageCacheEviction(delete = { file ->
            if (file == second) {
                cache.writing(first) {
                    check(first.mkdir())
                    synchronized(stamps) { stamps.edit().putLong(first.name, 123L).apply() }
                }
            }
            file.delete()
        })
        cache.cleanup(folder.root, stamps, 0)
        assertEquals(123L, stamps.getLong(first.name, -1L))
        assertFalse(stamps.contains(second.name))
    }
}
