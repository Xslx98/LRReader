package com.lanraragi.reader.stats

import org.junit.Assert.assertEquals
import org.junit.Test

/** One namespace is one category, in the order of docs/plan-library-stats-2026-12.md (D2). */
class TagCategoriesTest {

    private fun stats(vararg namespaces: String) = namespaces.map { TagStat(it, "v", 1) }

    @Test
    fun categoriesFollowTheFixedOrder() {
        val shuffled = stats(
            "language", "", "artist", "male", "other", "series", "event", "group", "female", "location",
            "parody", "category", "mixed", "character",
        )

        assertEquals(
            listOf(
                "female", "male", "mixed", "artist", "group", "parody", "series", "character", "other",
                "location", "", "category", "language", "event",
            ),
            TagCategories.group(shuffled).map { it.namespace },
        )
    }

    @Test
    fun namespacesOfTheUserStandBeforeTheDescriptiveOnes_theBiggestFirst() {
        val grouped = TagCategories.group(
            listOf(
                TagStat("language", "chinese", 90), TagStat("zine", "a", 2), TagStat("shelf", "b", 2),
                TagStat("shelf", "c", 5), TagStat("", "full color", 1), TagStat("mood", "d", 2),
            )
        )

        assertEquals(listOf("", "shelf", "mood", "zine", "language"), grouped.map { it.namespace })
    }

    @Test
    fun bookkeepingAndExcludedNamespacesAreLeftOut() {
        val grouped = TagCategories.group(
            stats("source", "date_added", "timestamp", "rating", "parody", "artist") + TagStat("group", "", 3),
            excluded = setOf("parody"),
        )

        assertEquals(listOf("artist"), grouped.map { it.namespace })
    }

    @Test
    fun tagsAreRankedByCountThenName() {
        val tags = TagCategories.group(
            listOf(TagStat("artist", "b", 2), TagStat("artist", "c", 9), TagStat("artist", "a", 2))
        ).single().tags

        assertEquals(listOf("c", "a", "b"), tags.map { it.value })
        assertEquals("artist:c", tags.first().tag)
    }
}
