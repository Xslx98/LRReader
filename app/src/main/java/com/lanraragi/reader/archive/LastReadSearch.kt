package com.lanraragi.reader.archive

import com.lanraragi.reader.client.api.data.LRRSearchResult
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.server.ServerCapabilityCache

/**
 * Keeps never-read archives out of a list sorted by last read.
 *
 * Servers up to 0.9.82 drop them from `sortby=lastread` themselves. After
 * upstream #1740 the server keeps them, behind the read ones in both orders,
 * and the same change adds the `lastread:>0` filter. An older server takes
 * that filter for a title search and answers with nothing, so it must only go
 * to a server that knows it.
 *
 * The version number cannot tell: upstream's dev branch, which has the change,
 * reports 0.9.81 while the released 0.9.82 does not have it. An unread archive
 * in a result sorted by last read can: only a server with the change sends one.
 */
object LastReadSearch {

    private const val SORT_LAST_READ = "lastread"
    private const val READ_ONLY = "lastread:>0"

    /**
     * Runs [request] with the filter to send. The first result that shows an
     * unread archive is asked for again with [READ_ONLY] added, and the server
     * is remembered. Callers keep their offsets: the read rows come first, so
     * they have the same positions with and without the filter.
     */
    suspend fun search(
        baseUrl: String,
        filter: String?,
        sortby: String?,
        request: suspend (filter: String?) -> LRRSearchResult,
    ): LRRSearchResult {
        if (sortby != SORT_LAST_READ) return request(filter)
        if (!ServerCapabilityCache.hasLastReadFilter(baseUrl)) {
            val result = request(filter)
            // A tank's time is summed up from the members whose files still
            // exist, so an old server can send a read tank with 0.
            if (result.data.none { it.lastreadtime <= 0 && !isTankoubonId(it.arcid) }) return result
            ServerCapabilityCache.setHasLastReadFilter(baseUrl)
        }
        return request(readOnly(filter))
    }

    /** First, so an unclosed quote in the user's text cannot swallow it. */
    private fun readOnly(filter: String?): String =
        if (filter.isNullOrBlank()) READ_ONLY else "$READ_ONLY,$filter"
}
