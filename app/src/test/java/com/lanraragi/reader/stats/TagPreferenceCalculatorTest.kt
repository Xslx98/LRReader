package com.lanraragi.reader.stats

import com.lanraragi.reader.dao.HistoryStatsRow
import com.lanraragi.reader.domain.Archive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tag-preference derivation (issue #19): each history archive contributes 1
 * count per tag (no weighting), in the library's categories, without the
 * bookkeeping namespaces and those that say nothing about taste.
 */
class TagPreferenceCalculatorTest {

    private fun rowWithTags(arcid: String, tags: Map<String, List<String>>) = HistoryStatsRow(
        arcid = arcid,
        serverProfileId = 1L,
        historyTime = 100L,
        archive = Archive(
            arcid = arcid, title = "t", tags = tags, pagecount = 10, progress = 1,
            extension = "zip", filename = "f.zip", thumbnailUrl = "", rating = 0f,
            isnew = false, lastreadtime = 0L, summary = null, serverProfileId = 1L,
        ),
    )

    private fun compute(vararg tags: Map<String, List<String>>, excluded: Set<String> = emptySet()) =
        TagPreferenceCalculator.compute(
            tags.mapIndexed { i, map -> rowWithTags(i.toString().padStart(40, '0'), map) }, excluded,
        ).associate { category -> category.namespace to category.tags.map { it.value to it.count } }

    @Test
    fun structuralNamespaces_neverAppear() {
        val stats = compute(
            mapOf(
                "date_added" to listOf("2024-01-01"),
                "timestamp" to listOf("123"),
                "source" to listOf("site"),
                "language" to listOf("chinese"),
                "category" to listOf("manga"),
                "event" to listOf("c99"),
                "artist" to listOf("alice"),
            )
        )

        assertEquals(mapOf("artist" to listOf("alice" to 1)), stats)
    }

    @Test
    fun serverExcludedNamespaces_alsoDropped_caseInsensitively() {
        // The admin excluded "artist" and "misc" server-side; the local stats
        // page must agree instead of surfacing namespaces the server hides.
        val stats = compute(
            mapOf("Artist" to listOf("alice"), "Misc" to listOf("full color"), "series" to listOf("touhou")),
            excluded = setOf("artist", "misc"),
        )

        assertEquals(mapOf("series" to listOf("touhou" to 1)), stats)
    }

    @Test
    fun countsOncePerArchive_groupsAndOrdersDeterministically() {
        val stats = compute(
            mapOf("artist" to listOf("alice"), "misc" to listOf("full color")),
            mapOf("artist" to listOf("alice", "bob"), "series" to listOf("touhou")),
            mapOf("parody" to listOf("touhou"), "misc" to listOf("full color")),
        )

        assertEquals(listOf("artist", "parody", "series", ""), stats.keys.toList())
        assertEquals(listOf("alice" to 2, "bob" to 1), stats["artist"])
        // A tag without a namespace is a category of its own, not "misc".
        assertEquals(listOf("full color" to 2), stats[""])
    }

    /** The snapshots keep the case a tag was written in; the server counts in lowercase. */
    @Test
    fun spellingsThatDifferInCase_areOneTag_countedOncePerArchive() {
        val stats = compute(
            mapOf("artist" to listOf("Alice", "alice"), "Artist" to listOf("ALICE")),
            mapOf("artist" to listOf("alice")),
        )

        assertEquals(mapOf("artist" to listOf("alice" to 2)), stats)
    }

    @Test
    fun emptyRows_produceNoCategories() {
        assertTrue(compute().isEmpty())
    }
}
