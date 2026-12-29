package com.lanraragi.reader.reading

enum class BookChoice {
    AUTO, ORDINARY, STRIP, BYPASS;

    companion object {
        fun from(fields: Map<String, Int>) = entries.getOrNull(fields["comic_type"] ?: 0) ?: AUTO
    }
}
enum class DirectionSource { PIN, MANUAL, GEOMETRY, CATEGORY, TAG, BUILT_IN, FALLBACK, DEFAULT }

data class DirectionDecision(val direction: Int, val source: DirectionSource, val type: ComicType? = null)

/** Inputs already restricted to the current server and book generation. */
class DirectionEvidence(
    val geometry: ComicType? = null,
    val rules: DirectionRules = DirectionRules(),
    val categories: Set<String> = emptySet(),
    val tags: String = "",
) {
    fun withTags(value: String) = DirectionEvidence(geometry, rules, categories, value)
}

data class ComicDirection(
    val enabled: Boolean,
    val legacy: Int,
    val ordinary: Int,
    val strip: Int,
    val fallback: Int? = null,
) {
    private val unknown get() = fallback ?: ordinary
    val needsEvidence get() = enabled && (ordinary != strip || unknown != ordinary)

    fun resolve(
        pin: Int? = null,
        choice: BookChoice = BookChoice.AUTO,
        evidence: () -> DirectionEvidence,
    ): DirectionDecision = when {
        pin != null -> DirectionDecision(pin, DirectionSource.PIN)
        !enabled -> DirectionDecision(legacy, DirectionSource.DEFAULT)
        choice == BookChoice.BYPASS -> DirectionDecision(unknown, DirectionSource.MANUAL)
        choice == BookChoice.ORDINARY -> mapped(ComicType.ORDINARY, DirectionSource.MANUAL)
        choice == BookChoice.STRIP -> mapped(ComicType.STRIP, DirectionSource.MANUAL)
        !needsEvidence -> DirectionDecision(ordinary, DirectionSource.DEFAULT)
        else -> infer(evidence())
    }

    private fun mapped(type: ComicType, source: DirectionSource) =
        DirectionDecision(if (type == ComicType.STRIP) strip else ordinary, source, type)

    private fun infer(input: DirectionEvidence): DirectionDecision {
        input.geometry?.let { return mapped(it, DirectionSource.GEOMETRY) }
        val rule = input.rules.match(input.categories, input.tags)
        return if (rule != null) mapped(rule.first, rule.second) else DirectionDecision(unknown, DirectionSource.FALLBACK)
    }
}

class DirectionRules(
    val categories: Map<String, ComicType> = emptyMap(),
    val tags: Map<String, ComicType> = emptyMap(),
) {
    fun match(ids: Set<String>, raw: String): Pair<ComicType, DirectionSource>? {
        ids.mapNotNull(categories::get).distinct().singleOrNull()?.let { return it to DirectionSource.CATEGORY }
        if (raw.length > 65536) return null
        val keys = raw.splitToSequence(',').mapNotNull(::tagKey).toSet()
        keys.mapNotNull(tags::get).distinct().singleOrNull()?.let { return it to DirectionSource.TAG }
        val builtIn = keys.any { it.substringBefore(':', "") in namespaces && it.substringAfter(':') in stripLabels }
        return if (builtIn) ComicType.STRIP to DirectionSource.BUILT_IN else null
    }

    companion object {
        private val separators = Regex("[\\s\\p{Zs}_-]+")
        private val namespaces = setOf("", "genre", "misc", "other", "format", "type", "tag")
        private val excluded = setOf("", "artist", "url", "source", "language", "group", "character", "parody", "http", "https")
        private val stripLabels = setOf("webtoon", "long strip", "vertical scrolling", "条漫", "條漫", "縦読み")

        /** Use the same canonical form when writing rules and evaluating metadata. */
        fun tagKey(raw: String): String? {
            val normalized = raw.trim().lowercase()
            val prefix = normalized.substringBefore(':', "").trim()
            if (':' in normalized && prefix in excluded) return null
            val value = normalized.substringAfter(':').trim().replace(separators, " ").trim()
            if (value.isEmpty() || ':' in value) return null
            return if (prefix.isEmpty()) value else "$prefix:$value"
        }
    }
}
