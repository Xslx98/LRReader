package com.lanraragi.reader.client.api

import java.util.PriorityQueue
import java.util.concurrent.atomic.AtomicInteger
import android.util.Log
import com.lanraragi.reader.client.api.data.LRRTagStat
import com.lanraragi.reader.module.Cacheable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.cancellation.CancellationException
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * In-memory cache for LANraragi tag statistics from /api/database/stats.
 * The app has one, on its client module (`ServiceRegistry.clientModule.tagCache`).
 *
 * The cache is populated asynchronously and queried synchronously for
 * fast tag suggestions in the search bar. A 10-minute TTL triggers a
 * background refresh on the next access after expiration.
 *
 * @param client transport for the fetches. The stats body can be several MB on
 *   large libraries, so it must not have the shared client's 30s call cap: the
 *   app passes its large-file client. Read at the first fetch, not before.
 */
class LRRTagCache(private val client: () -> OkHttpClient) : Cacheable {

    private class CacheSnapshot(val tags: List<LRRTagStat>) {
        // Statistics need all namespaces. Build the smaller suggestion index
        // once, in server order: tied heap entries depend on insertion order.
        val searchable = tags.filter { it.namespace !in EXCLUDED_NAMESPACES }
        val keys = searchable.map { "${it.namespace ?: ""}:${it.text}".lowercase() }
    }

    @Volatile
    private var snapshot = CacheSnapshot(emptyList())

    /** Base URL of the server this cache is about: see [startOverFor]. */
    @Volatile
    private var serverUrl: String? = null

    @Volatile
    private var lastFetchTime: Long = 0

    /** Last fetch ATTEMPT; a failing or empty server is retried only after [RETRY_MS]. */
    @Volatile
    private var lastAttemptTime: Long = 0

    /**
     * Bumped by [clear] (profile switch). A refresh that started before the
     * switch compares it before publishing, so it cannot repopulate the
     * cache with the previous server's tags.
     */
    private val generation = AtomicInteger(0)

    /** Prevents concurrent network refreshes. */
    private val refreshMutex = Mutex()

    /**
     * Fetch tag stats from the server if the cache is empty or stale.
     * Safe to call from a coroutine; network I/O happens inside [LRRDatabaseApi].
     * Uses a mutex with double-check to prevent concurrent refreshes.
     * The server is [activeBaseUrl], read when the fetch starts (after
     * [generation] is sampled, so a profile switch in between is caught).
     *
     * @param activeBaseUrl the active server's base URL, or null when none is
     *   configured (the fetch then fails and backs off). A supplier, not a
     *   value, so it is read after [generation] is sampled.
     * @return the cached tag list (may be stale if the fetch fails)
     */
    suspend fun getTags(activeBaseUrl: () -> String?): List<LRRTagStat> {
        if (serverUrl != activeBaseUrl() || needsRefresh()) {
            refreshMutex.withLock {
                startOverFor(activeBaseUrl())
                // Double-check after acquiring lock
                if (needsRefresh()) {
                    try {
                        fetch(activeBaseUrl)
                    } catch (e: CancellationException) {
                        throw e // never swallow cooperative cancellation
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed to fetch tag stats: ${e.message}")
                        // Return stale cache or empty list
                    }
                }
            }
        }
        return snapshot.tags
    }

    /**
     * The tags for a screen that shows them, which [getTags] cannot serve: it
     * hides a failed fetch and takes a server without tags for an empty
     * cache. Throws when a fetch was needed and failed, except that an
     * unforced call falls back to the tags of an earlier one from the same server.
     */
    suspend fun requireTags(force: Boolean, activeBaseUrl: () -> String?): List<LRRTagStat> = refreshMutex.withLock {
        startOverFor(activeBaseUrl())
        val loaded = lastFetchTime != 0L
        if (!force && loaded && System.currentTimeMillis() - lastFetchTime <= TTL_MS) return@withLock snapshot.tags
        try {
            fetch(activeBaseUrl)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (force || !loaded) throw e
            Log.w(TAG, "Showing the earlier tag stats")
            snapshot.tags
        }
    }

    /**
     * Drops another server's tags and its failed attempt: adding or editing a
     * server makes another one active without a [clear]. Call with [refreshMutex] held.
     */
    @Synchronized
    private fun startOverFor(baseUrl: String?) {
        if (serverUrl == baseUrl) return
        clear()
        serverUrl = baseUrl
    }

    /** One fetch, published unless the server changed meanwhile. Call with [refreshMutex] held. */
    private suspend fun fetch(activeBaseUrl: () -> String?): List<LRRTagStat> {
        lastAttemptTime = System.currentTimeMillis()
        val startedIn = generation.get()
        try {
            val baseUrl = activeBaseUrl() ?: throw IOException("No server configured")
            val fetched = LRRDatabaseApi.getTagStats(client(), baseUrl)
            val next = CacheSnapshot(fetched)
            synchronized(this) {
                if (generation.get() == startedIn) {
                    if (activeBaseUrl() == baseUrl) {
                        snapshot = next
                        serverUrl = baseUrl
                        lastFetchTime = System.currentTimeMillis()
                        return fetched
                    } else {
                        clear()
                    }
                }
            }
            return emptyList()
        } catch (e: CancellationException) {
            // A cancelled fetch (the screen that asked went away) did not
            // reach the server: the next open retries at once, not after RETRY_MS.
            lastAttemptTime = 0
            throw e
        }
    }

    /**
     * @return true if the cache has been populated at least once.
     */
    fun isPopulated(): Boolean = snapshot.tags.isNotEmpty()

    /**
     * @return true if the cache needs a refresh (empty or expired).
     */
    fun needsRefresh(): Boolean {
        val now = System.currentTimeMillis()
        if (now - lastAttemptTime < RETRY_MS && (snapshot.tags.isEmpty() || now - lastFetchTime > TTL_MS)) {
            // Just tried and got nothing usable: back off instead of refetching
            // on every search-bar open.
            return false
        }
        return snapshot.tags.isEmpty() || now - lastFetchTime > TTL_MS
    }

    /**
     * Synchronous, in-memory filter of cached tags.
     * No network I/O — safe to call from the UI thread.
     * Uses precomputed lowercase keys for efficient matching.
     *
     * @param keyword the user's search input
     * @param limit maximum number of results to return
     * @return matching tags sorted by weight (descending)
     */
    fun suggest(keyword: String, limit: Int = 20): List<LRRTagStat> {
        if (keyword.isBlank()) return emptyList()
        val lower = keyword.lowercase()
        val snap = snapshot
        val currentTags = snap.searchable
        val currentKeys = snap.keys
        // Bounded top-k (min-heap of `limit`) instead of collecting and
        // sorting every match: tens of thousands of tags per keystroke.
        if (limit <= 0 || currentTags.isEmpty()) return emptyList()
        val top = PriorityQueue<LRRTagStat>(minOf(limit, currentTags.size) + 1) { a, b ->
            a.weight.compareTo(b.weight)
        }
        for (i in currentTags.indices) {
            if (currentKeys[i].contains(lower)) {
                top.add(currentTags[i])
                if (top.size > limit) top.poll()
            }
        }
        return top.sortedByDescending { it.weight }
    }

    /**
     * Clear the cache. Called when switching server profiles so that
     * tags from the previous server do not appear as suggestions.
     */
    @Synchronized
    fun clear() {
        generation.incrementAndGet()
        lastAttemptTime = 0
        snapshot = CacheSnapshot(emptyList())
        serverUrl = null
        lastFetchTime = 0
    }

    override fun clearCache() {
        clear()
    }

    private companion object {
        const val TAG = "LRRTagCache"
        const val RETRY_MS = 60 * 1000L
        const val TTL_MS = 10 * 60 * 1000L // 10 minutes

        /** Meta-namespaces to exclude from suggestions. */
        val EXCLUDED_NAMESPACES = setOf("date_added", "source")
    }
}
