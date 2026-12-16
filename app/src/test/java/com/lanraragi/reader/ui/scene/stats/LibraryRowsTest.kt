package com.lanraragi.reader.ui.scene.stats

import com.lanraragi.reader.stats.TagCategories
import com.lanraragi.reader.stats.TagCoverage
import com.lanraragi.reader.stats.TagStat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What each view of the library lists: the Overview, one category, a filter. */
class LibraryRowsTest {

    private val translations = mapOf("glasses" to "眼镜", "alice" to "爱丽丝")

    private val categories = LibraryRows.label(
        TagCategories.group(
            (1..12).map { TagStat("female", "tag $it", it) } + listOf(
                TagStat("female", "glasses", 40),
                TagStat("male", "glasses", 50),
                TagStat("artist", "alice", 4),
                TagStat("artist", "glassworks", 1),
            )
        )
    ) { translations[it.value] ?: it.value }

    private fun page(selected: String? = null, filter: String = "") =
        LibraryRows.page(categories, selected, filter, TagCoverage(100, 10), hideCompleted = true)

    private fun ranks(page: LibraryPage) = page.rows.map { it as LibraryRow.Rank }

    @Test
    fun overview_hasTheSummaryThenEveryCategoryWithItsTopTags() {
        val page = page()

        assertEquals(LibraryRow.Summary(TagCoverage(100, 10), hideCompleted = true), page.rows.first())
        val sections = page.rows.drop(1).map { it as LibraryRow.Section }
        assertEquals(listOf("female", "male", "artist"), sections.map { it.namespace })
        assertEquals(LibraryRows.OVERVIEW_TAGS, sections.first().tags.size)
        assertEquals("眼镜", sections.first().tags.first().label)
        assertEquals(13, sections.first().total)
    }

    @Test
    fun category_ranksAllItsTags_relativeToTheFirst() {
        val page = page(selected = "female")

        assertEquals("female", page.selected)
        assertEquals(13, page.rows.size)
        assertEquals(1f, ranks(page).first().share)
        assertEquals(1f / 40, ranks(page).last().share)
    }

    @Test
    fun filterInTheOverview_searchesEveryCategory_withoutBars() {
        val found = ranks(page(filter = " GLASS "))

        assertEquals(listOf("male:glasses", "female:glasses", "artist:glassworks"), found.map { it.tag.stat.tag })
        assertTrue(found.all { it.share == null })
    }

    @Test
    fun filterMatchesTheTranslationToo_andStaysInTheCategory() {
        assertEquals(listOf("male:glasses"), ranks(page("male", "眼镜")).map { it.tag.stat.tag })
        assertEquals(listOf("artist:alice"), ranks(page(filter = "爱丽")).map { it.tag.stat.tag })
        assertEquals(listOf(LibraryRow.NoMatch), page("male", "alice").rows)
    }

    /** A namespace typed with its colon narrows the list to it. */
    @Test
    fun filterMatchesTheWholeTag() {
        assertEquals(2, page(filter = "Artist:").rows.size)
        assertEquals(listOf("male:glasses"), ranks(page(filter = "male:")).map { it.tag.stat.tag })
    }

    /** Otherwise "male" would list every female tag, and "art" every artist. */
    @Test
    fun filterDoesNotMatchTheNameOfTheCategory() {
        assertEquals(listOf(LibraryRow.NoMatch), page(filter = "male").rows)
        assertEquals(listOf(LibraryRow.NoMatch), page("artist", "art").rows)
    }

    @Test
    fun anUncountedLibrary_hasNoSummaryLine() {
        val page = LibraryRows.page(categories, null, "", TagCoverage(0, 0), hideCompleted = false)

        assertEquals(LibraryRow.Summary(null, hideCompleted = false), page.rows.first())
    }

    @Test
    fun aCategoryThatIsGone_isTheOverview() {
        val page = page(selected = "parody")

        assertNull(page.selected)
        assertTrue(page.rows.first() is LibraryRow.Summary)
    }

    @Test
    fun coverage_isLow_whenMoreThanHalfLackContentTags() {
        assertFalse(TagCoverage(10, 5).mostlyLacking)
        assertTrue(TagCoverage(10, 6).mostlyLacking)
    }
}
