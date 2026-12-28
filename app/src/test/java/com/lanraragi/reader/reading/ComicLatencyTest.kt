package com.lanraragi.reader.reading

import org.junit.Assert.*
import org.junit.Test

class ComicLatencyTest {
    private fun frame(elapsed: Long) = TargetFrame(8, 2, 1, true, true, 0, elapsed - 1, elapsed)
    private val expected = TargetAnchor(2, 1)

    @Test
    fun incompleteWorkloadsCannotPass() {
        for (invalid in listOf(
            frame(100).copy(total = 0), frame(100).copy(page = 1), frame(100).copy(segment = 0),
            frame(100).copy(opaque = false), frame(100).copy(restored = false),
            frame(100).copy(presented = null), frame(100).copy(draw = 102),
        )) {
            assertThrows(IllegalArgumentException::class.java) { invalid.elapsed(expected) }
        }
        assertThrows(IllegalArgumentException::class.java) { ComicLatency.p95(emptyList()) }
        assertThrows(IllegalArgumentException::class.java) { ComicLatency.p95(List(99) { 8L }) }
    }

    @Test
    fun p95UsesMatchedDeltasNotDifferenceOfPercentiles() {
        val deltas = List(100) { i ->
            val base = frame(300L - i)
            val candidate = frame(300)
            candidate.elapsed(expected) - base.elapsed(expected)
        }
        assertEquals(94L, ComicLatency.p95(deltas))
    }

    @Test
    fun comparisonRequiresEveryRouteAndMatchingConditions() {
        val pair = LaunchPair("cold", 1, 1, expected, frame(100), frame(160))
        val routes = setOf("cold", "local")
        assertThrows(IllegalArgumentException::class.java) { ComicLatency.deltas(routes, listOf(pair)) }
        val local = pair.copy(route = "local")
        assertThrows(IllegalArgumentException::class.java) {
            ComicLatency.deltas(routes, listOf(pair, local.copy(candidateFixture = 2)))
        }
        assertEquals(mapOf("local" to listOf(60L), "cold" to listOf(60L)), ComicLatency.deltas(routes, listOf(pair, local)))
    }
}
