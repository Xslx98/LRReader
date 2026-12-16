package com.lanraragi.reader.stats

/**
 * One tag and the number of archives that carry it. [namespace] is
 * lowercase, and empty for a tag that has none.
 */
data class TagStat(val namespace: String, val value: String, val count: Int) {
    /** The tag as the server stores it. */
    val tag: String get() = if (namespace.isEmpty()) value else "$namespace:$value"
}

/** The tags of one namespace, the most used first. */
data class TagCategory(val namespace: String, val tags: List<TagStat>)

/**
 * The one way tags are grouped on the statistics page: a namespace is a
 * category and is never merged with another, in a fixed order by what people
 * look for (docs/plan-library-stats-2026-12.md, D2).
 */
object TagCategories {

    private val FIRST = listOf(
        "female", "male", "mixed", "artist", "group", "parody", "series", "character", "other", "location", "",
    )

    /** What a book is rather than what it is about: last in the library, left out of the reader's preferences. */
    val DESCRIPTIVE = listOf("category", "language", "event")

    /** Bookkeeping, never shown. */
    private val HIDDEN = setOf("source", "date_added", "timestamp", "rating")

    private val MOST_USED_FIRST = compareByDescending<TagStat> { it.count }.thenBy { it.value }

    /** [stats] by category, without [excluded] namespaces; a category without tags does not appear. */
    fun group(stats: Iterable<TagStat>, excluded: Set<String> = emptySet()): List<TagCategory> =
        stats.filter { it.value.isNotEmpty() && it.namespace !in HIDDEN && it.namespace !in excluded }
            .groupBy { it.namespace }
            .map { (namespace, tags) -> TagCategory(namespace, tags.sortedWith(MOST_USED_FIRST)) }
            .sortedWith(
                compareBy<TagCategory> { rank(it.namespace) }
                    .thenByDescending { category -> category.tags.sumOf { it.count } }
                    .thenBy { it.namespace }
            )

    /** Namespaces the user made up share one place, between the two lists. */
    private fun rank(namespace: String): Int {
        val first = FIRST.indexOf(namespace)
        if (first >= 0) return first
        return FIRST.size + 1 + DESCRIPTIVE.indexOf(namespace)
    }
}
