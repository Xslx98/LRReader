package com.lanraragi.reader.reading

import org.junit.Assert.*
import org.junit.Test

class ComicDirectionTest {
    private val mapping = ComicDirection(enabled = true, legacy = 0, ordinary = 1, strip = 2, fallback = 0)
    private val rules = DirectionRules(
        categories = mapOf("a" to ComicType.STRIP, "b" to ComicType.ORDINARY),
        tags = mapOf("genre:long strip" to ComicType.ORDINARY, "other:vertical" to ComicType.STRIP),
    )
    private val labels = "genre: Long_strip, webtoon"

    @Test
    fun higherPriorityStopsEvaluationEvenWhenDirectionEqualsDefault() {
        val manual = BookChoice.STRIP
        val pin = mapping.resolve(1, manual) { error("Pinned") }
        assertEquals(DirectionSource.PIN, pin.source)
        assertEquals(1, pin.direction)
        assertEquals(2, mapping.resolve(null, manual) { error("Manual") }.direction)
        assertEquals(0, mapping.resolve(null, BookChoice.BYPASS) { error("Bypass") }.direction)
        assertEquals(0, mapping.copy(enabled = false).resolve(null, manual) { error("Disabled") }.direction)
        assertEquals(1, mapping.copy(strip = 1, fallback = null).resolve { error("Equivalent") }.direction)
        val actual = mapping.resolve { DirectionEvidence(ComicType.ORDINARY, rules, setOf("a"), labels) }
        assertEquals(DirectionSource.GEOMETRY, actual.source)
        assertEquals(1, actual.direction)
    }

    @Test
    fun sameTierConflictsFallThroughWithoutPromotingMetadata() {
        fun resolve(ids: Set<String>, tags: String) = mapping.resolve { DirectionEvidence(null, rules, ids, tags) }
        assertEquals(DirectionSource.CATEGORY, resolve(setOf("a"), labels).source)
        assertEquals(DirectionSource.TAG, resolve(setOf("a", "b"), labels).source)
        assertEquals(1, resolve(emptySet(), labels).direction)
        val builtIn = resolve(emptySet(), "$labels, other:vertical")
        assertEquals(DirectionSource.BUILT_IN, builtIn.source)
        assertEquals(2, builtIn.direction)
        val missing = resolve(setOf("deleted"), "artist:webtoon, source:webtoon, manhwa, webcomic, genre:my long strip")
        assertEquals(DirectionSource.FALLBACK, missing.source)
        assertNull(missing.type)
        assertEquals(0, missing.direction)
        for (label in listOf("WebToon", "misc:条漫", "genre:vertical-scrolling", "縦読み")) {
            assertEquals(DirectionSource.BUILT_IN, resolve(emptySet(), label).source)
        }
    }

    @Test
    fun customNamespacesAreExactAndOversizedEvidenceAbstains() {
        val custom = DirectionRules(tags = mapOf("layout:vertical" to ComicType.STRIP))
        fun infer(tags: String) = mapping.resolve { DirectionEvidence(rules = custom, tags = tags) }.source
        assertEquals(DirectionSource.TAG, infer("layout:Vertical"))
        assertEquals(DirectionSource.FALLBACK, infer("artist:vertical, layout:webtoon"))
        assertEquals(DirectionSource.BUILT_IN, infer("VERTICAL　SCROLLING"))
        assertEquals(DirectionSource.FALLBACK, infer("webtoon," + "x".repeat(65536)))
    }
}
