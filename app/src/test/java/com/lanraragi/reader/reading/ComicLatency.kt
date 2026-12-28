package com.lanraragi.reader.reading

/** Test-only trace reduction. Times use the same monotonic clock and nanoseconds. */
internal data class TargetAnchor(val page: Int, val segment: Int)

internal data class TargetFrame(
    val total: Int,
    val page: Int,
    val segment: Int,
    val opaque: Boolean,
    val restored: Boolean,
    val start: Long,
    val draw: Long,
    val presented: Long?,
) {
    fun elapsed(target: TargetAnchor): Long {
        require(page in 0 until total && page == target.page && segment == target.segment)
        require(opaque && restored)
        val end = requireNotNull(presented)
        require(start >= 0 && start <= draw && draw <= end)
        return end - start
    }
}

/** Fixture IDs identify identical content, cache, device, build variant and network conditions. */
internal data class LaunchPair(
    val route: String,
    val baselineFixture: Int,
    val candidateFixture: Int,
    val target: TargetAnchor,
    val baseline: TargetFrame,
    val candidate: TargetFrame,
)

internal object ComicLatency {
    fun deltas(expected: Set<String>, pairs: List<LaunchPair>): Map<String, List<Long>> {
        require(expected.isNotEmpty())
        val grouped = pairs.groupBy { it.route }
        require(grouped.keys == expected)
        return grouped.mapValues { (_, launches) ->
            launches.map {
                require(it.baselineFixture == it.candidateFixture && it.baseline.total == it.candidate.total)
                it.candidate.elapsed(it.target) - it.baseline.elapsed(it.target)
            }
        }
    }

    fun p95(deltas: List<Long>): Long {
        require(deltas.size >= 100) { "Exploratory only: fewer than 100 pairs" }
        return deltas.sorted()[deltas.size - deltas.size / 20 - 1]
    }
}
