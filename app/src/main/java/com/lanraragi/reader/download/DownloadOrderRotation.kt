package com.lanraragi.reader.download

/**
 * The download list is ordered by DOWNLOAD_TIME (newest first), so a drag
 * reorder is stored by rotating the times inside the moved slice: every row
 * keeps the slots' times and takes the time of the slot it lands in.
 * Rows that share a time with the slice are pulled apart, so the new order holds.
 */
object DownloadOrderRotation {

    /**
     * New DOWNLOAD_TIME per arcid after moving the row at [from] to [to] in
     * [rows] (arcid to time, in shown order): the rows between the two
     * positions, plus any tied neighbour pulled apart from them. An
     * out-of-range or no-op move returns an empty map.
     */
    fun rotatedTimes(rows: List<Pair<String, Long>>, from: Int, to: Int): Map<String, Long> {
        if (from == to || from !in rows.indices || to !in rows.indices) return emptyMap()
        val lo = minOf(from, to)
        val hi = maxOf(from, to)
        // The rows in their new order; times stay with the slots.
        val order = rows.map { it.first }.toMutableList()
        order.add(to, order.removeAt(from))
        // Rows saved before DownloadRepository.nextDownloadTime can share a
        // time (one "download selected" batch), and equal times keep no
        // order. So the run of rows tied with the slice's top is pulled apart
        // too: from the top of that run down, each slot takes at most 1 ms
        // less than the one above, past the slice for as long as a row below
        // would still tie or pass it.
        var start = lo
        while (start > 0 && rows[start - 1].second == rows[start].second) start--
        val result = LinkedHashMap<String, Long>()
        var previous = rows[start].second
        var i = start + 1
        while (i < rows.size) {
            val time = minOf(rows[i].second, previous - 1)
            if (i > hi && time == rows[i].second) break
            if (i >= lo || time != rows[i].second) result[order[i]] = time
            previous = time
            i++
        }
        if (start == lo) result[order[lo]] = rows[lo].second
        return result
    }
}
