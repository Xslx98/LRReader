package com.lanraragi.reader.stats

import android.util.Log
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRSearchApi
import com.lanraragi.reader.client.api.LRRTagCache
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.server.excludedNamespaces
import kotlinx.coroutines.CancellationException

/**
 * How many archives the library has and how many of them have no content
 * tag: the server's "untagged", which also counts archives that only have an
 * artist, a series, a language or the like (`Database.pm`).
 */
data class TagCoverage(val total: Int, val lacking: Int) {
    val mostlyLacking: Boolean get() = lacking * 2 > total
}

/** Where the library statistics come from: the server's own tag statistics and its search. */
open class LibraryStatsSource(
    private val tagCache: () -> LRRTagCache = { ServiceRegistry.clientModule.tagCache },
) {

    /** [conn]'s tags by category; [force] skips the cache. Throws when the server does not answer. */
    open suspend fun tags(conn: ServerConnection, force: Boolean): List<TagCategory> {
        val stats = tagCache().requireTags(force) { conn.baseUrl }
            .map { TagStat(it.namespace.orEmpty().trim().lowercase(), it.text, it.weight) }
        return TagCategories.group(stats, excludedNamespaces(conn))
    }

    /** Zero archives while the server builds its search index; null when it does not answer. */
    open suspend fun coverage(conn: ServerConnection): TagCoverage? = try {
        val untagged = LRRSearchApi.searchArchives(
            conn.client, conn.baseUrl,
            filter = null, category = null, start = 0, sortby = null, order = null,
            newonly = false, untaggedonly = true,
        )
        TagCoverage(untagged.recordsTotal, untagged.recordsFiltered)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.w(TAG, "No tag coverage", e)
        null
    }

    private companion object {
        const val TAG = "LibraryStatsSource"
    }
}
