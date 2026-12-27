package com.lanraragi.reader.download.search

import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.domain.splitNamespace

/**
 * Local search over the Downloads list. A download matches when the whole key
 * appears in its title, or when every comma-separated term matches one of its
 * tags: a `namespace:value` term matches that tag exactly, a bare term matches
 * any tag's value. Case is ignored throughout.
 */
internal class DownloadSearchMatcher(key: String) {
    private val trimmed = key.trim()
    private val terms = trimmed.split(',').map { it.trim() }.filter { it.isNotEmpty() }.map(::splitNamespace)

    fun matches(info: DownloadInfo): Boolean {
        if (trimmed.isEmpty() || info.title?.contains(trimmed, ignoreCase = true) == true) return true
        val tags = info.simpleTags ?: return false
        return terms.isNotEmpty() && terms.all { term -> tags.any { tag -> termMatches(term, tag) } }
    }

    // Match splitNamespace's first non-leading colon and trimmed halves without
    // allocating substrings or arrays in the inner loop.
    private fun termMatches(term: Array<String>, tag: String): Boolean {
        val start = tag.indexOfFirst { !it.isWhitespace() }.let { if (it < 0) tag.length else it }
        val colon = tag.indexOf(':', start).takeIf { it > start }
        if (term.size == 2 && (colon == null || !tag.matchesPart(start, colon, term[0]))) return false
        return tag.matchesPart(colon?.plus(1) ?: start, tag.length, term.last())
    }

    private fun String.matchesPart(start: Int, end: Int, term: String): Boolean {
        var left = start
        var right = end
        while (left < right && this[left].isWhitespace()) left++
        while (right > left && this[right - 1].isWhitespace()) right--
        return right - left == term.length && regionMatches(left, term, 0, term.length, ignoreCase = true)
    }
}
