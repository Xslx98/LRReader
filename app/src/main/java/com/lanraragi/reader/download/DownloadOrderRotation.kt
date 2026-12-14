package com.lanraragi.reader.download

/**
 * The download list is ordered by DOWNLOAD_TIME (newest first), so a drag
 * reorder is stored by rotating the times inside the moved slice: every row
 * keeps the slots' times and takes the time of the slot it lands in.
 * Slots that share a time are first pulled apart, so the new order holds.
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
        val slotTimes = rows.subList(lo, hi + 1).map { it.second }.toMutableList()
        // Rows saved before DownloadRepository.nextDownloadTime can share a
        // time (one "download selected" batch); equal slot times would rotate
        // into the same order and the drag would undo itself. Below the top
        // slot, each slot takes at most 1 ms less than the one above it.
        for (i in 1 until slotTimes.size) {
            if (slotTimes[i] >= slotTimes[i - 1]) slotTimes[i] = slotTimes[i - 1] - 1
        }
        val moved = rows.subList(lo, hi + 1).map { it.first }.toMutableList()
        moved.add(to - lo, moved.removeAt(from - lo))
        return moved.withIndex().associate { (i, arcid) -> arcid to slotTimes[i] }
    }
}
