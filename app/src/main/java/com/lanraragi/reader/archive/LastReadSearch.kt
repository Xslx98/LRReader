package com.lanraragi.reader.archive

import com.lanraragi.reader.client.api.data.LRRSearchResult
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.server.ServerCapabilityCache

/**
 * Keeps never-read archives out of a list sorted by last read.
 *
 * Servers 0.9.10 to 0.9.82 drop them from `sortby=lastread` themselves. After
 * upstream #1740 the server keeps them, behind the read ones in both orders,
 * and the same change adds the `lastread:>0` filter. An older server takes
 * that filter for a title search and answers with nothing.
 *
 * The version number cannot tell the two apart: upstream's dev branch, which
 * has the change, reports 0.9.81 while the released 0.9.82 does not have it.
 * So a page that shows something unread is asked for again with the filter,
 * and a server that finds matches for it is remembered as having it.
 */
object LastReadSearch {

    private const val SORT_LAST_READ = "lastread"
    private const val READ_ONLY = "lastread:>0"

    /**
     * Runs [request] with the filter to send, twice when the answer has to
     * be asked for again. Callers keep their offsets: the read rows come
     * first, so they have the same positions with and without the filter.
     */
    suspend fun search(
        baseUrl: String,
        filter: String?,
        sortby: String?,
        request: suspend (filter: String?) -> LRRSearchResult,
    ): LRRSearchResult {
        if (sortby != SORT_LAST_READ) return request(filter)
        if (ServerCapabilityCache.hasLastReadFilter(baseUrl)) return request(readOnly(filter))
        val plain = request(filter)
        val (read, unread) = plain.data.partition { it.lastreadtime > 0 }
        if (unread.isEmpty()) return plain
        val filtered = request(readOnly(filter))
        // The total counts matches before this offset too, so it is above 0
        // even when the read rows ended on an earlier page.
        if (filtered.recordsFiltered > 0) {
            ServerCapabilityCache.setHasLastReadFilter(baseUrl)
            return filtered
        }
        // No match at all: nothing was ever read, or the server does not know
        // the filter. A read row says the latter. So can an unread tank alone:
        // a tank's time is summed up from the members whose files still exist,
        // so a server that drops unread rows can send a read tank with 0.
        return if (read.isEmpty() && unread.any { !isTankoubonId(it.arcid) }) filtered else plain
    }

    internal fun expression(baseUrl: String, filter: String?, sortby: String?): String? =
        if (!filter.isNullOrBlank() && sortby == SORT_LAST_READ && ServerCapabilityCache.hasLastReadFilter(baseUrl)) {
            readOnly(filter)
        } else filter

    /** First, so an unclosed quote in the user's text cannot swallow it. */
    private fun readOnly(filter: String?): String =
        if (filter.isNullOrBlank()) READ_ONLY else "$READ_ONLY,$filter"
}
