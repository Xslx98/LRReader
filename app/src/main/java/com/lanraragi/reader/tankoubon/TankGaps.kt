package com.lanraragi.reader.tankoubon

import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.tankoubon.EpisodeMarkers.NUMERAL
import com.lanraragi.reader.tankoubon.EpisodeMarkers.RANGE
import com.lanraragi.reader.tankoubon.EpisodeMarkers.UNITS

/** Conservative end markers. Never infer from a title's sort position. */
internal object TankGaps {
    class Gap(val series: String, val unit: String, val number: Int)
    class Report {
        val gaps = mutableListOf<Gap>()
        val duplicates = mutableListOf<Int>()
        val extras = mutableListOf<Int>()
        val unknown = mutableListOf<Int>()
    }
    private class Span(val series: String, val unit: String, val range: IntRange, val part: String)

    private val latin = Regex(
        """(?:\b(vol(?:ume)?|ch(?:apter)?|ep(?:isode)?)\.?|(#))\s*(\d+)(?:\s*$RANGE\s*(\d+))?$""",
        RegexOption.IGNORE_CASE,
    )
    private val east = Regex("""(?<![0-9.第])第?\s*($NUMERAL)(?:\s*$RANGE\s*第?($NUMERAL))?\s*([$UNITS])$""")
    private val extra = Regex("""番外|\b(extra|special|bonus)\b""", RegexOption.IGNORE_CASE)
    private val revision = Regex("""[（(【\[]?(?:修正版?|改訂版|revised)[)）】\]]?$""", RegexOption.IGNORE_CASE)
    private val ambiguous = Regex("""[\d.]$|$RANGE\s*$""")

    private fun number(raw: String) = raw.takeIf { it.length <= 8 && '.' !in it }
        ?.let(EpisodeMarkers::numberValue)?.toPlainString()?.toIntOrNull()

    private fun parse(title: String): Span? {
        val clean = revision.replace(EpisodeMarkers.normalizeWidth(title).trim(), "").trim()
        val markerText = clean.trimEnd(')', '）', ']', '】')
        val tail = EpisodeMarkers.SUB_ORDER.findAll(markerText).lastOrNull { it.range.last == markerText.lastIndex }
        val text = if (tail == null) clean else markerText.take(tail.range.first).trimEnd('(', '（', '[', '【').trim()
        val match = latin.find(text)
        val marker = match ?: east.find(text) ?: return null
        val series = text.take(marker.range.first).trim()
        if (series.isEmpty() || (match == null && ambiguous.containsMatchIn(series))) return null
        val fields = marker.groupValues
        val unit = if (match == null) fields[3].replace('话', '話') else when (fields[1].lowercase()) {
            "vol", "volume" -> "vol"
            "ch", "chapter" -> "ch"
            "" -> "#"
            else -> "ep"
        }
        val index = if (match == null) 1 else 3
        val first = number(fields[index]) ?: 0
        val last = number(fields[index + 1].ifEmpty { fields[index] }) ?: return null
        if (first !in 1..999 || last !in first..999) return null
        return Span(series, unit, first..last, tail?.let { it.groupValues[1] + it.groupValues[2] }.orEmpty())
    }

    fun analyze(titles: List<String>): Report {
        val report = Report()
        val groups = mutableMapOf<Pair<String, String>, MutableList<Pair<Int, Span>>>()
        titles.forEachIndexed { i, title ->
            if (extra.containsMatchIn(title)) {
                report.extras += i
            } else {
                val span = parse(title)
                if (span == null) report.unknown += i
                else groups.getOrPut(span.series.lowercase() to span.unit) { mutableListOf() }.add(i to span)
            }
        }
        for (group in groups.values) inspect(group, report)
        return report
    }

    private fun inspect(group: List<Pair<Int, Span>>, report: Report) {
        var end = 0
        val ends = mutableMapOf<String, Int>()
        for ((index, span) in group.sortedBy { it.second.range.first }) {
            val start = span.range.first
            val overlap = if (span.part.isEmpty()) end else maxOf(ends[""] ?: 0, ends[span.part] ?: 0)
            if (start <= overlap) report.duplicates += index
            if (end > 0 && start - end - 1 <= MAX_GAPS - report.gaps.size) {
                for (n in end + 1 until start) report.gaps += Gap(span.series, span.unit, n)
            }
            end = maxOf(end, span.range.last)
            ends[span.part] = maxOf(ends[span.part] ?: 0, span.range.last)
        }
    }

    fun rank(gap: Gap, members: List<Archive>, hits: List<Archive>): List<Pair<Archive, String>> {
        val seen = members.mapTo(mutableSetOf()) { it.arcid }
        val artists = members.flatMap { it.tags["artist"].orEmpty() }.toSet()
        return hits.mapNotNull { hit ->
            val span = parse(hit.title) ?: return@mapNotNull null
            if (!span.series.equals(gap.series, true) || span.unit != gap.unit ||
                gap.number !in span.range
            ) return@mapNotNull null
            if (extra.containsMatchIn(hit.title) || !seen.add(hit.arcid)) return@mapNotNull null
            hit to hit.tags["artist"].orEmpty().firstOrNull { it in artists }.orEmpty()
        }.sortedByDescending { it.second.isNotEmpty() }
    }

    private const val MAX_GAPS = 100
}
