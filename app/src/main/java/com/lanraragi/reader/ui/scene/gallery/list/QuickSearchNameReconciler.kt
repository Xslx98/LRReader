package com.lanraragi.reader.ui.scene.gallery.list

import com.lanraragi.reader.domain.splitNamespace
import com.lanraragi.reader.dao.QuickSearch

/**
 * Decides which quick-search names the bookmarks drawer rewrites when it
 * loads the list (EhViewer legacy: tag-shaped names are shown translated
 * when tag translations are on).
 *
 * The old code also did the reverse — with translations OFF it overwrote
 * every colon-free name with the entry's keyword and persisted that. Since
 * v1.21.0 a category quick search has no keyword (the category id carries
 * the filter), so that branch wiped such names to NULL on the next drawer
 * load, and it clobbered user-chosen names and the "Category · keyword"
 * defaults as well. That branch is gone: with translations off, names are
 * never touched.
 */
internal object QuickSearchNameReconciler {

    /**
     * Mutates `name` in place for the entries that need it and returns those
     * entries (the caller persists them). [translate] receives the two parts
     * of a `namespace:tag` name.
     */
    fun reconcile(
        list: List<QuickSearch>,
        showTranslations: Boolean,
        translate: (Array<String>) -> String
    ): List<QuickSearch> {
        if (!showTranslations) return emptyList()
        val changed = mutableListOf<QuickSearch>()
        for (qs in list) {
            val name = qs.name ?: continue
            val translated = translateTerms(name, translate)
            if (translated != name) {
                qs.name = translated
                changed.add(qs)
            }
        }
        return changed
    }

    /**
     * [name] with each of its `namespace:tag` terms translated and joined by
     * a comma, as the search itself is; [name] as it is when none translates.
     * Names saved before the comma have their terms two spaces apart, and
     * EhViewer's `"tag$"` marks around the tag.
     */
    fun translateTerms(name: String, translate: (Array<String>) -> String): String {
        var changed = false
        val terms = name.split(TERM_SEPARATOR).filter { it.isNotEmpty() }.map { term ->
            val plain = term.replace("\"", "").replace("$", "")
            val parts = splitNamespace(plain)
            val translated = if (parts.size == 2) translate(parts) else plain
            // Compared with the parts: the split drops the spaces around the colon.
            if (translated == parts.joinToString(":")) return@map plain
            changed = true
            translated
        }
        return if (changed) terms.joinToString(", ") else name
    }

    private val TERM_SEPARATOR = Regex(" *, *| {2,}")
}
