package com.lanraragi.reader.archive

/**
 * Turns a tag the user tapped into the LANraragi query that finds exactly
 * the archives carrying it. The server (`Search.pm`, `compute_search_filter`)
 * reads a filter as comma-separated terms: `ns:value$` is one exact tag,
 * `ns:value` also matches every tag that starts with it, and a bare value
 * matches anywhere in any tag. EhViewer's `ns:"value$"` matches nothing there.
 */
object TagQuery {

    private const val EXACT = '$'
    private const val QUOTE = '"'
    private const val EXCLUDE = '-'

    /**
     * Characters the server rewrites (`_` and `%` to wildcards, the others
     * escaped) even in an exact term, whose lookup is then literal: an exact
     * query for such a tag finds nothing.
     */
    private const val REWRITTEN = "_%[]^\\"

    /**
     * The query for [tag], written as the server stores it: `namespace:value`,
     * or the bare value (see [com.lanraragi.reader.domain.tagText]). A tag
     * with a [REWRITTEN] character falls back to the prefix match, where the
     * rewriting works; one that starts with `-` is quoted, or it would exclude
     * the tag. Quotes always mean exact, so a tag that needs both gives up its
     * `-`, which a bare term finds anywhere in a tag.
     */
    fun exact(tag: String): String {
        val text = tag.trim()
        return when {
            text.isEmpty() -> text
            text.any { it in REWRITTEN } -> text.trimStart(EXCLUDE)
            text.startsWith(EXCLUDE) -> "$QUOTE$text$QUOTE$EXACT"
            else -> "$text$EXACT"
        }
    }

    /** [query] without the marks [exact] adds, for names shown to the user. */
    fun readable(query: String): String =
        query.split(',').joinToString(", ") { it.trim().removeSuffix("$EXACT").removeSurrounding("$QUOTE") }
}
