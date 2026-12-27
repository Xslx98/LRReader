package com.lanraragi.reader.cover

import com.lanraragi.reader.util.CacheBudget
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PreviewDiskStoreTest {
    @get:Rule val temp = TemporaryFolder()
    private val a = PreviewKey(1, "https://one.test", "same", 0, "v1")
    private val b = a.copy(profile = 2)
    private val c = a.copy(page = 1)

    @Test
    fun sourceScopeVersionAndPageSurviveRestart() {
        val disk = PreviewDiskStore(temp.root)
        disk.write(a, byteArrayOf(1), disk.epoch, 16)
        disk.write(b, byteArrayOf(2), disk.epoch, 16)
        val cold = PreviewDiskStore(temp.root)
        assertArrayEquals(byteArrayOf(1), cold.read(a))
        assertArrayEquals(byteArrayOf(2), cold.read(b))
        assertNull(cold.read(c))
        assertNull(cold.read(a.copy(source = "https://two.test")))
        assertNull(cold.read(a.copy(revision = "v2")))
        assertFalse(temp.root.walkTopDown().any { it.name.contains("same") || it.name.contains("one.test") })
    }

    @Test
    fun recentHitsSurviveEvictionAndDisablingRejectsOutstandingWriters() {
        var now = 1_700_000_000_000L
        val disk = PreviewDiskStore(temp.root) { now += 2000; now }
        disk.write(a, byteArrayOf(1), disk.epoch, 2)
        disk.write(b, byteArrayOf(2), disk.epoch, 2)
        assertArrayEquals(byteArrayOf(1), disk.read(a))
        disk.write(c, byteArrayOf(3), disk.epoch, 2)
        assertNull(disk.read(b))
        assertArrayEquals(byteArrayOf(1), disk.read(a))
        val old = disk.epoch
        disk.resize(0)
        disk.write(a, byteArrayOf(4), old, 2)
        assertNull(disk.read(a))
        assertNull(disk.read(c))
        assertEquals(0L, temp.root.walkTopDown().filter { it.isFile }.sumOf { it.length() })
    }

    @Test
    fun profilePurgeIsSelectiveAndStaleWritersCannotResurrectData() {
        val disk = PreviewDiskStore(temp.root)
        val old = disk.epoch
        disk.write(a, byteArrayOf(1), old, 4)
        disk.write(b, byteArrayOf(2), old, 4)
        disk.clear(1)
        disk.write(a, byteArrayOf(3), old, 4)
        assertNull(disk.read(a))
        assertArrayEquals(byteArrayOf(2), disk.read(b))
        disk.clear()
        assertNull(disk.read(b))
    }

    @Test
    fun quotaDoesNotStealExistingFloors() {
        val mib = 1024L * 1024
        assertEquals(0L, CacheBudget.previewAllowance(128 * mib, 50 * mib))
        for (quota in listOf(300, 500, 800)) {
            val allowance = CacheBudget.previewAllowance(128 * mib, quota * mib, 80 * mib)
            org.junit.Assert.assertTrue(allowance in 1..128 * mib)
            val existing = listOf(500 to 64, 200 to 16, 80 to 32)
                .sumOf { CacheBudget.scale(it.first * mib, it.second * mib, quota * mib) }
            org.junit.Assert.assertTrue(existing + allowance <= quota * mib * 0.9)
        }
        assertEquals(128 * mib, CacheBudget.previewAllowance(128 * mib, 0))
        assertEquals(0L, CacheBudget.previewAllowance(0, 2048 * mib))
        assertEquals(128 * mib, CacheBudget.previewAllowance(128 * mib, 2048 * mib))
    }
}
