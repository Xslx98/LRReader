package com.lanraragi.reader.ui.scene.stats

import com.lanraragi.reader.stats.TagCategory
import com.lanraragi.reader.stats.TagCoverage
import com.lanraragi.reader.stats.TagStat

/** A tag with the text it is shown as: its translation, or the tag's own value. */
data class LabelledTag(val stat: TagStat, val label: String) {
    val isTranslated: Boolean get() = label != stat.value
}

data class LabelledCategory(val namespace: String, val tags: List<LabelledTag>)

/** One row of the library's list. */
sealed interface LibraryRow {

    /** The library in one line, and what the counts below do not cover. */
    data class Summary(val coverage: TagCoverage?, val hideCompleted: Boolean) : LibraryRow

    /** A category in the Overview: its most used [tags] out of [total]. */
    data class Section(val namespace: String, val tags: List<LabelledTag>, val total: Int) : LibraryRow

    /** One tag in a ranking; [share] is its count relative to the category's first, null in a mixed list. */
    data class Rank(val tag: LabelledTag, val share: Float?) : LibraryRow

    data object NoMatch : LibraryRow
}

/** What the library page shows: the categories to pick from, the one picked and its rows. */
data class LibraryPage(
    val categories: List<String>,
    /** Null for the Overview. */
    val selected: String?,
    val filter: String,
    val rows: List<LibraryRow>,
)

/** Turns the library's tags into the rows of one category, the Overview or a filter. */
object LibraryRows {

    /** Tags a category shows in an overview. */
    const val OVERVIEW_TAGS = 8

    fun label(categories: List<TagCategory>, translate: (TagStat) -> String): List<LabelledCategory> =
        categories.map { category ->
            LabelledCategory(category.namespace, category.tags.map { LabelledTag(it, translate(it)) })
        }

    fun page(
        categories: List<LabelledCategory>,
        selected: String?,
        filter: String,
        coverage: TagCoverage?,
        hideCompleted: Boolean,
    ): LibraryPage {
        // A reload can have emptied the category the user was in.
        val category = categories.firstOrNull { it.namespace == selected }
        val words = filter.trim()
        val rows = when {
            words.isNotEmpty() -> {
                val scope = category?.let(::listOf) ?: categories
                matches(scope, words).ifEmpty { listOf(LibraryRow.NoMatch) }
            }
            category != null -> ranking(category)
            else -> listOf(LibraryRow.Summary(coverage?.takeIf { it.total > 0 }, hideCompleted)) +
                categories.map { LibraryRow.Section(it.namespace, it.tags.take(OVERVIEW_TAGS), it.tags.size) }
        }
        return LibraryPage(categories.map { it.namespace }, category?.namespace, filter, rows)
    }

    private fun ranking(category: LabelledCategory): List<LibraryRow> =
        category.tags.map { LibraryRow.Rank(it, share(it, category)) }

    private fun matches(scope: List<LabelledCategory>, words: String): List<LibraryRow> = scope
        .flatMap { category ->
            category.tags
                .filter { fits(it, words) }
                .map { LibraryRow.Rank(it, if (scope.size == 1) share(it, category) else null) }
        }
        .sortedWith(compareByDescending<LibraryRow.Rank> { it.tag.stat.count }.thenBy { it.tag.stat.value })

    /** By the text shown or the value; the namespace only counts when it is typed out (`artist:al`). */
    private fun fits(tag: LabelledTag, words: String): Boolean =
        tag.label.contains(words, ignoreCase = true) ||
            tag.stat.value.contains(words, ignoreCase = true) ||
            (':' in words && tag.stat.tag.startsWith(words, ignoreCase = true))

    private fun share(tag: LabelledTag, category: LabelledCategory): Float =
        tag.stat.count.toFloat() / category.tags.first().stat.count.coerceAtLeast(1)
}
