package com.lanraragi.reader.reading

import android.content.SharedPreferences
import androidx.core.content.edit
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference

/** One coordinator for the app's disposable reader cache. No lock spans a network read. */
internal class PageCacheEviction(
    private val listFiles: (File) -> Array<File>? = { it.listFiles() },
    private val delete: (File) -> Boolean = File::delete,
) {
    private val writers = ConcurrentHashMap<File, Int>()

    private val touched = AtomicReference<MutableSet<File>>()

    private val requests = Any()
    private var running = false
    private var pending: Long? = null

    /** Serialize writer registration with eviction of that directory. Multiple page
     * writes can run concurrently. Protect a write even if it finishes during a scan. */
    fun <T> writing(dir: File, block: () -> T): T {
        writers.compute(dir) { _, count ->
            touched.get()?.add(dir)
            (count ?: 0) + 1
        }
        return try {
            block()
        } finally {
            writers.compute(dir) { _, count ->
                touched.get()?.add(dir)
                count?.minus(1)?.takeIf { it > 0 }
            }
        }
    }

    /** Concurrent requests share a pass, with one trailing scan for changes that
     * arrived during measurement. The lower budget wins within a pending batch. */
    fun cleanup(root: File, stamps: SharedPreferences, budget: Long) {
        synchronized(requests) {
            if (running) {
                pending = minOf(pending ?: budget, budget)
                return
            }
            running = true
        }
        var limit = budget
        try {
            while (true) {
                val changed = ConcurrentHashMap.newKeySet<File>()
                touched.set(changed)
                sweep(root, stamps, limit, changed)
                touched.set(null)
                synchronized(requests) {
                    val next = pending
                    if (next == null) {
                        running = false
                        return
                    }
                    pending = null
                    limit = next
                }
            }
        } catch (failure: Throwable) {
            synchronized(requests) {
                touched.set(null)
                pending = null
                running = false
            }
            throw failure
        }
    }

    private class Entry(val dir: File, val size: Long, val access: Long)

    private fun sweep(root: File, stamps: SharedPreferences, limit: Long, changed: Set<File>) {
        val access = stamps.all
        val dirs = listFiles(root) ?: return
        val stale = access.keys.toMutableSet()
        val entries = ArrayList<Entry>(dirs.size)
        var total = 0L
        for (dir in dirs) {
            val bytes = size(dir)
            if (bytes != null || !gone(dir)) stale.remove(dir.name)
            if (bytes != null) {
                total += bytes
                entries.add(Entry(dir, bytes, access[dir.name] as? Long ?: 0L))
            }
        }
        if (total > limit) entries.sortBy { it.access }
        for (entry in entries) {
            if (total <= limit) break
            writers.compute(entry.dir) { dir, active ->
                if (active == null && dir !in changed) {
                    total -= evict(entry, stale)
                }
                active
            }
        }
        // Batch preference changes. ensureCacheDir uses this same small critical
        // section, so reopening a just-evicted directory cannot lose its stamp.
        if (stale.isNotEmpty()) synchronized(stamps) {
            stamps.edit {
                for (name in stale) {
                    // A pre-existing writer marks the sweep only when it exits.
                    val dir = File(root, name)
                    if (!writers.containsKey(dir) && dir !in changed) remove(name)
                }
            }
        }
    }

    private fun children(dir: File): Array<File>? =
        if (Files.isSymbolicLink(dir.toPath())) null else listFiles(dir)

    private fun gone(dir: File): Boolean = Files.notExists(dir.toPath(), LinkOption.NOFOLLOW_LINKS)

    private fun size(dir: File): Long? = children(dir)?.sumOf { it.length() }

    private fun evict(entry: Entry, removed: MutableSet<String>): Long {
        val dir = entry.dir
        val files = children(dir)
        files?.forEach { delete(it) }
        if ((files != null && delete(dir)) || gone(dir)) {
            removed.add(dir.name)
            return entry.size
        }
        // Partial failure: retain the stamp and only credit observed savings.
        return entry.size - (size(dir) ?: entry.size)
    }
}
