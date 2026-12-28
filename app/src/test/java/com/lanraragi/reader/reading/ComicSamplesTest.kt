package com.lanraragi.reader.reading

import org.junit.Assert.*
import org.junit.Test
import kotlin.random.Random

class ComicSamplesTest {
    @Test
    fun probesUseDistinctUnseenInteriorPagesInPriorityOrder() {
        assertEquals(listOf(50, 25, 75, 2, 4), ComicSamples.targets(100, emptySet(), 5))
        assertEquals(listOf(25, 75, 2), ComicSamples.targets(100, setOf(50), 3))
        assertEquals(listOf(0), ComicSamples.targets(1, emptySet(), 12))
        assertEquals(emptyList<Int>(), ComicSamples.targets(2, emptySet(), 12))
        assertEquals(listOf(1), ComicSamples.targets(3, emptySet(), 12))
        assertTrue(ComicSamples.targets(0, emptySet(), 12).isEmpty())
        assertTrue(ComicSamples.targets(Int.MAX_VALUE, emptySet(), 12).all { it > 0 })
    }

    @Test
    fun representativeSetSurvivesSequentialReadAndShuffledReplay() {
        val pages = List(1000) { BodyPage(it, 1000, 1500) }
        fun retained(input: List<BodyPage>) = input.fold(emptyList<BodyPage>()) { saved, page ->
            ComicSamples.retain(1000, saved + page)
        }
        val sample = retained(pages)
        assertEquals(12, sample.size)
        assertTrue(sample.map { it.index }.containsAll(listOf(250, 500, 750)))
        assertEquals(sample, retained(pages.shuffled(Random(21100))))
        assertEquals(sample, ComicSamples.retain(1000, sample + BodyPage(500, 0, 0)))
    }

    @Test
    fun trustedEvidenceResistsOneOutlierButNotDistributedReversal() {
        val previous = GeometryResult(ComicType.STRIP, 2)
        val pages = listOf(700, 1400, 720, 1500).mapIndexed { i, h -> BodyPage(10 + i * 20, 1000, h) }
        assertEquals(previous, ComicGeometry.update(100, pages.take(1), previous))
        assertEquals(ComicType.ORDINARY, ComicGeometry.update(100, pages, previous).type)
    }

    @Test
    fun earlyClusterCannotCrowdOutTheRestOfTheBook() {
        val input = ((1..10).toList() + listOf(40, 48, 70, 72)).map { BodyPage(it, 1000, 1450) }
        val kept = ComicSamples.retain(100, input)
        assertTrue(kept.any { it.index == 40 })
        assertTrue(kept.any { it.index == 48 })
        assertTrue(kept.any { it.index >= 70 })
        val disputed = input + BodyPage(40, 1000, 3000)
        assertEquals(ComicSamples.retain(100, disputed), ComicSamples.retain(100, disputed.reversed()))
    }

    @Test
    fun substantialDistributedContradictionRetractsAnEarlyGuess() {
        val former = GeometryResult(ComicType.STRIP, 2)
        val intro = listOf(2, 15).map { BodyPage(it, 1000, 3200) }
        assertNull(ComicGeometry.classify(100, intro).type)
        val rest = (20..90 step 10).map { BodyPage(it, 1000, 1500) }
        assertNull(ComicGeometry.update(100, intro + rest, former).type)
        val mixed = listOf(3100, 700, 3100, 700, 3100).mapIndexed { i, h -> BodyPage(i * 10 + 10, 1000, h) }
        assertNull(ComicGeometry.classify(100, mixed).type)
        val stronger = GeometryResult(ComicType.ORDINARY, 10)
        val weaker = (20..80 step 20).map { BodyPage(it, 1000, 3100) }
        assertEquals(stronger, ComicGeometry.update(100, weaker, stronger))
    }

    @Test
    fun everyProbeOccupiesItsOwnRegionEvenWhenTheBudgetExpands() {
        for (size in (3..500).toList() + Int.MAX_VALUE) {
            val probes = ComicSamples.targets(size, emptySet(), 12)
            assertEquals(minOf(12, size - 2), probes.size)
            val retained = ComicSamples.retain(size, probes.map { BodyPage(it, 100, 200) })
            assertEquals("size $size", probes.toSet(), retained.map { it.index }.toSet())
            assertTrue(ComicSamples.targets(size, probes.toSet(), 12).isEmpty())
        }
    }

    @Test
    fun fullCacheCanStillRetractOnContraryDistributedEvidence() {
        val pages = ComicSamples.targets(120, emptySet(), 12).map { BodyPage(it, 1000, 1500) }
        assertNull(ComicGeometry.update(120, pages, GeometryResult(ComicType.STRIP, 12)).type)
    }
}
