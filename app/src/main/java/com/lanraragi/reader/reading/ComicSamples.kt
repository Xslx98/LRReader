package com.lanraragi.reader.reading

import kotlin.math.abs

object ComicSamples {
    const val LIMIT = 12

    /** Partition only the interior. Reserve independent early probes on longer books. */
    private class Regions(val total: Int) {
        val early = if (total >= 24) 2 else 0
        val start = 1 + early * 2
        val length = total - 1 - start
        val count = minOf(length, LIMIT - early)

        fun slot(index: Int): Int = if (index < start) (index - 1) / 2
            else early + ((index - start).toLong() * count / length).toInt()

        fun centre(slot: Int): Int {
            if (slot < early) return (slot + 1) * 2
            // slot(i) rounds down, so both boundaries of its inverse interval round up.
            fun boundary(n: Int) = (n.toLong() * length + count - 1) / count
            val region = slot - early
            return start + ((boundary(region) + boundary(region + 1) - 1) / 2).toInt()
        }
    }

    internal fun region(total: Int, index: Int): Int? = when {
        total == 1 && index == 0 -> 0
        index in 1 until total - 1 -> Regions(total).slot(index)
        else -> null
    }

    fun targets(total: Int, known: Set<Int>, budget: Int, pending: Set<Int> = emptySet()): List<Int> {
        if (total <= 0 || total == 2 || budget <= 0) return emptyList()
        if (total == 1) return listOf(0).filterNot { it in known || it in pending }
        val regions = Regions(total)
        val used = BooleanArray(LIMIT)
        for (page in known) if (page in 1 until total - 1) used[regions.slot(page)] = true
        val positions = mutableListOf<Int>()
        fun offer(index: Int) {
            val page = index.coerceIn(1, total - 2)
            val slot = regions.slot(page)
            if (page !in pending && !used[slot] && positions.size < budget) {
                positions.add(page)
                used[slot] = true
            }
        }
        offer(total / 2)
        offer(total / 4)
        offer((total * 3L / 4).toInt())
        offer(2)
        offer(4)
        for (slot in 0 until regions.early + regions.count) offer(regions.centre(slot))
        return positions
    }

    /** One representative per region. Replaying a subset cannot crowd out late pages. */
    fun retain(total: Int, pages: List<BodyPage>): List<BodyPage> {
        if (total <= 0) return emptyList()
        val slots = arrayOfNulls<BodyPage>(LIMIT)
        val body = if (total == 1) 0..0 else 1 until total - 1
        val regions = Regions(total)
        for (page in pages) {
            if (page.index !in body || page.width <= 0 || page.height <= 0) continue
            val slot = if (total == 1) 0 else regions.slot(page.index)
            val current = slots[slot]
            if (current == null || prefer(page, current, regions)) slots[slot] = page
        }
        return slots.filterNotNull()
    }

    private fun prefer(page: BodyPage, old: BodyPage, regions: Regions): Boolean {
        val total = regions.total
        fun rank(index: Int): Int = when (index) {
            total / 2, total / 4, (total * 3L / 4).toInt() -> -1
            else -> abs(index - regions.centre(regions.slot(index)))
        }
        val rankOrder = rank(page.index).compareTo(rank(old.index))
        return when {
            rankOrder != 0 -> rankOrder < 0
            page.index != old.index -> page.index < old.index
            page.width != old.width -> page.width > old.width
            else -> page.height > old.height
        }
    }
}
