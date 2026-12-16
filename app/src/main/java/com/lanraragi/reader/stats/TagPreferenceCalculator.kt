package com.lanraragi.reader.stats

import com.lanraragi.reader.dao.HistoryStatsRow
import com.lanraragi.reader.domain.BARE_TAG_BUCKET

/**
 * Pure tag-preference derivation (issue #19) over the history archives'
 * tag snapshots: each archive contributes 1 count per tag (rule kept
 * deliberately explainable — no progress weighting), in the library's
 * categories ([TagCategories]) without those that say nothing about taste
 * ([TagCategories.DESCRIPTIVE]).
 *
 * Counted in lowercase, as the server's own statistics are; the snapshots
 * keep the case the tags were written in.
 */
object TagPreferenceCalculator {

    /**
     * @param excluded admin-configured namespaces from `/api/info` (already
     *   lowercase), dropped in addition to the built-in ones.
     */
    fun compute(rows: List<HistoryStatsRow>, excluded: Set<String> = emptySet()): List<TagCategory> {
        val counts = HashMap<Pair<String, String>, Int>()
        for (row in rows) {
            for (tag in tagsOf(row, excluded)) counts.merge(tag, 1, Int::plus)
        }
        return TagCategories.group(
            counts.map { (tag, count) -> TagStat(tag.first, tag.second, count) },
            TagCategories.DESCRIPTIVE.toSet(),
        )
    }

    /** The archive's tags, each once: namespace (none for the app's bucket of bare tags) and value. */
    private fun tagsOf(row: HistoryStatsRow, excluded: Set<String>): Set<Pair<String, String>> =
        row.archive?.tags.orEmpty()
            .filterKeys { it.lowercase() !in excluded }
            .flatMapTo(HashSet()) { (namespace, values) ->
                val name = namespace.lowercase()
                val category = if (name == BARE_TAG_BUCKET) "" else name
                values.map { category to it.lowercase() }
            }
}
