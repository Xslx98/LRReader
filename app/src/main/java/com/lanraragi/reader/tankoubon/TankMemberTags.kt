package com.lanraragi.reader.tankoubon

import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.domain.TagGroup
import com.lanraragi.reader.domain.parseLrrTagString

/**
 * The read-only "from members" tags of the tank detail page: what the
 * members carry that the tank itself does not. A tank's tags are only its
 * OWN tags (owner ruling 2026-12-06): the client never copies member tags
 * into it, and LANraragi 0.9.80+ already shows the members' tags on the
 * tank's search row. This view is for display only and is never written.
 */
object TankMemberTags {

    /** Per-archive facts that say nothing about the tank as a whole. */
    private val excludedNamespaces: Set<String> = setOf("date_added", "timestamp", "source", "rating")

    /**
     * The members' tags grouped by namespace, in first-seen member order,
     * deduped case-insensitively (first spelling kept), minus
     * [excludedNamespaces] and minus every tag [ownTags] already holds.
     */
    fun of(ownTags: String, members: List<Archive>): List<TagGroup> {
        val own = parseLrrTagString(ownTags)
            .flatMap { (ns, values) -> values.map { key(ns, it) } }
            .toHashSet()
        val seen = HashSet<String>()
        val grouped = LinkedHashMap<String, MutableList<String>>()
        for (member in members) {
            for ((ns, values) in member.tags) {
                if (ns.trim().lowercase() in excludedNamespaces) continue
                for (value in values) {
                    val k = key(ns, value)
                    if (k in own || !seen.add(k)) continue
                    grouped.getOrPut(ns.trim()) { ArrayList() }.add(value.trim())
                }
            }
        }
        return grouped.map { (ns, values) -> TagGroup(ns, values) }
    }

    private fun key(namespace: String, value: String) = "${namespace.trim().lowercase()}:${value.trim().lowercase()}"
}
