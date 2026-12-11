package com.lanraragi.reader.download

/**
 * The download list is ordered by DOWNLOAD_TIME (newest first), so a drag
 * reorder is stored by rotating the times inside the moved slice: every row
 * keeps the slots' times and takes the time of the slot it lands in.
 */
object DownloadOrderRotation {

    /**
     * New DOWNLOAD_TIME per arcid after moving the row at [from] to [to] in
     * [rows] (arcid to time, in shown order). Only the rows between the two
     * positions change; an out-of-range or no-op move returns an empty map.
     */
    fun rotatedTimes(rows: List<Pair<String, Long>>, from: Int, to: Int): Map<String, Long> {
        if (from == to || from !in rows.indices || to !in rows.indices) return emptyMap()
        val lo = minOf(from, to)
        val hi = maxOf(from, to)
        val slotTimes = rows.subList(lo, hi + 1).map { it.second }
        val moved = rows.subList(lo, hi + 1).map { it.first }.toMutableList()
        moved.add(to - lo, moved.removeAt(from - lo))
        return moved.withIndex().associate { (i, arcid) -> arcid to slotTimes[i] }
    }
}
