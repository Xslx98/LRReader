package com.lanraragi.reader.reading

import org.junit.Assert.assertEquals
import org.junit.Test

class ComicGeometryTest {
    @Test
    fun separatedInteriorVotesMatchTheMajorityAndSpreadRulesInEveryOrder() {
        val heights = intArrayOf(80, 150, 220, 500)
        // Six distinct regions beyond the cover, all at least one eighth of the book apart.
        for (pattern in 0 until 4096) {
            val pages = List(6) { i -> BodyPage(10 + i * 15, 100, heights[(pattern shr (2 * i)) and 3]) }
            val spreads = pages.filter { it.band == AspectBand.LANDSCAPE }
            val ordinary = spreads.size >= 2 && pages.all { it.band <= AspectBand.PORTRAIT } &&
                pages.any { it.band == AspectBand.PORTRAIT && it.index in spreads.first().index..spreads.last().index }
            val expected = when {
                pages.count { it.band >= AspectBand.STRONG } >= 5 -> ComicType.STRIP
                ordinary -> ComicType.ORDINARY
                else -> null
            }
            assertEquals("pattern $pattern", expected, ComicGeometry.classify(100, pages).type)
        }
    }

    @Test
    fun interiorPagesOutweighCoverButRepeatedObservationsCannotVoteTwice() {
        val first = BodyPage(10, 1000, 3000)
        val second = BodyPage(30, 1000, 5100)
        val cover = BodyPage(0, 1000, 12000)
        assertEquals(ComicType.STRIP, ComicGeometry.classify(40, listOf(first, second)).type)
        assertEquals(null, ComicGeometry.classify(40, listOf(first, cover, first)).type)
    }

    private fun identify(vararg heights: Int, total: Int = 41): ComicType? =
        ComicGeometry.classify(total, heights.mapIndexed { i, h -> BodyPage(6 + i * 5, 1000, h) }).type

    @Test
    fun boundariesOutliersAndConflict() {
        assertEquals(null, identify(2999, 2999))
        assertEquals(null, identify(3000, 3000, 1500))
        assertEquals(null, identify(3000, 3000, 1500, 1500))
        assertEquals(ComicType.STRIP, identify(3000, 5000, 1500, 4500))
        assertEquals(null, identify(5000, 0, -1))
        assertEquals(null, identify(1500, 1500, 1500, 1500, 250))
        assertEquals(ComicType.ORDINARY, identify(760, 1499, 850, 1600))
        assertEquals(null, identify(760, 1499, 850, 3100))
        assertEquals(null, identify(760, 850, 750))
    }

    @Test
    fun shortBooksAndIntroAreNotOrdinaryBodyEvidence() {
        fun result(size: Int, vararg indices: Int) =
            ComicGeometry.classify(size, indices.map { BodyPage(it, 1000, 10000) }).type
        assertEquals(ComicType.STRIP, result(1, 0))
        assertEquals(null, ComicGeometry.classify(1, listOf(BodyPage(0, 1000, 9999))).type)
        assertEquals(null, result(2, 0, 1))
        assertEquals(null, result(3, 0, 1, 2))
        assertEquals(ComicType.STRIP, result(4, 1, 2))
        assertEquals(null, result(120, 1, 2, 3, 4))
        assertEquals(null, result(120, 61, 62))
        assertEquals(null, result(120, 0, 1, 119, 120))
        assertEquals(null, result(Int.MAX_VALUE, Int.MAX_VALUE - 2, Int.MAX_VALUE - 3))
    }

    @Test
    fun ratiosAreExactAtEveryBoundaryIncludingHugeImages() {
        val heights = listOf(1000, 1001, 1800, 1801, 2299, 2300, 2999, 3000, 4999, 5000, 9999, 10000)
        assertEquals(
            listOf("LANDSCAPE", "PORTRAIT", "PORTRAIT", "WEAK", "WEAK", "SUGGESTIVE", "SUGGESTIVE",
                "STRONG", "STRONG", "EXTREME", "EXTREME", "LONG"),
            heights.map { BodyPage(1, 1000, it).band.name },
        )
        assertEquals(AspectBand.PORTRAIT, BodyPage(1, 1_500_000_000, Int.MAX_VALUE).band)
    }

    @Test
    fun provisionalAndContradictoryEvidenceDoNotMasqueradeAsTrustedResults() {
        fun read(vararg heights: Int) =
            ComicGeometry.classify(41, heights.mapIndexed { i, h -> BodyPage(6 + i * 6, 1000, h) })
        assertEquals(GeometryConfidence.UNKNOWN, read().confidence)
        assertEquals(GeometryConfidence.LIKELY, read(9000).confidence)
        assertEquals(null, read(9000).type)
        assertEquals(GeometryConfidence.AMBIGUOUS, read(9000, 1400).confidence)
        assertEquals(GeometryConfidence.CLEAR, read(3000, 3200).confidence)
    }


    @Test fun distributedInteriorSamplesKeepPortraitOnlyBooksUnknownAndMapIndependentStrips() {
        val mapping = ComicDirection(true, 0, 0, 2)
        for (total in listOf(40, 97, 200)) {
            fun classify(vararg heights: Int): DirectionDecision {
                val indices = ComicSamples.targets(total, emptySet(), 3)
                val pages = heights.mapIndexed { i, h -> BodyPage(indices[i], 1000, h) }
                val type = ComicGeometry.classify(total, pages).type
                return mapping.resolve { DirectionEvidence(geometry = type) }
            }
            assertEquals(DirectionSource.FALLBACK, classify(1414, 1580, 1500).source)
            assertEquals(0, classify(1414, 1580, 1500).direction)
            assertEquals(DirectionSource.GEOMETRY, classify(3600, 5700).source)
            assertEquals(2, classify(5700, 6100).direction)
            assertEquals(2, classify(10000, 12000).direction)
        }
    }
}
