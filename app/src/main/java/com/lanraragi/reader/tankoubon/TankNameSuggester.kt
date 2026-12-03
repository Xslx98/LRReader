package com.lanraragi.reader.tankoubon

/**
 * Name suggestion for a tankoubon created from a selection (spec
 * 2026-09-22 §9, reworked 2026-11-29): what the member titles have in common
 * once their per-volume noise is gone, found by character similarity so
 * titles without spaces (CJK) work as well as spaced ones.
 *
 * 1. **Clean** each title ([strip]): leading and trailing bracket blocks
 *    (nesting-aware, so `[Circle (Artist)]` is one block), episode markers
 *    ([EpisodeMarkers], plus a trailing bare number), separator residue.
 * 2. **Similarity** of two cleaned titles: their longest common subsequence
 *    over the longer length, case-insensitive ([similarity]).
 * 3. **Center**: the title most similar to all the others (ties: the
 *    earliest). It replaces "the first title" as the fallback, so the
 *    selection order only breaks ties.
 * 4. **Outliers**: titles less than [CORE_SIMILARITY] similar to the center
 *    sit out — unless that would leave fewer than half, or there are only two
 *    titles (then nobody can be called the odd one).
 * 5. **Common part**: the longest substring every remaining title shares,
 *    trimmed to whole Latin words and balanced brackets; a candidate that
 *    trims down to something too short (step 6) gives way to the next one.
 * 6. **Too short** (under 2 CJK / 3 Latin characters, or — unless the center
 *    starts with it — under 30 % of the center): when no common part passes,
 *    the cleaned center; when even that is too short, the center as given.
 * 7. **Circle / artist**: the leading `[…]` block (translation-group blocks
 *    excluded) that more than half of the remaining titles carry is put in
 *    front, as written: `[Circle (Artist)] Title`.
 *
 * Pure and allocation-bounded: at most [MAX_CENTER_POOL] titles take part in
 * choosing the center; every title is still compared to it.
 */
object TankNameSuggester {

    private const val MIN_LENGTH = 2
    private const val MIN_LATIN_LENGTH = 3
    private const val MIN_CENTER_FRACTION = 0.3
    private const val CORE_SIMILARITY = 0.5
    private const val MAX_CENTER_POOL = 40

    private const val OPENERS = "[(【（"
    private const val CLOSERS = "])】）"
    private const val SQUARE_OPENERS = "[【"
    private const val SEPARATORS = "\\-–—~～・·:：_/"
    private val EMPTY_BRACKETS = Regex("[\\[(【（]\\s*[\\])】）]")
    private val EDGE_SEPARATORS = Regex("^[\\s$SEPARATORS]+|[\\s$SEPARATORS]+$")
    private val TRAILING_NUMBER = Regex("[\\s$SEPARATORS]*(?:${EpisodeMarkers.ARABIC})\\s*$")
    private val WHITESPACE = Regex("\\s+")

    /** Leading `[…]` blocks that name a translation or release, not a circle or artist. */
    private val NOT_AN_AUTHOR = Regex(
        "汉化|漢化|翻訳|翻译|翻譯|中文|中国|中國|機翻|机翻|嵌字|個人|个人|字幕|DL版|無修正|无修正|" +
            "chinese|english|translat|decensor|uncensor|digital",
        RegexOption.IGNORE_CASE,
    )

    /** The suggestion; null only when every title is blank. */
    fun suggest(titles: List<String>): String? {
        val items = titles.filter { it.isNotBlank() }.map { Item(it.trim(), strip(it)) }
        if (items.isEmpty()) return null
        val usable = items.filter { it.clean.isNotEmpty() }
        if (usable.isEmpty()) return items.first().original

        val center = usable[centerIndex(usable.map { it.clean })]
        val core = coreGroup(usable, center)
        val common = commonPart(core.map { it.clean }, center.clean)
        val name = when {
            common.isNotEmpty() -> common
            !tooShort(center.clean, center.clean) -> center.clean
            else -> center.original
        }
        val author = majorityAuthor(core) ?: return name
        return if (name.startsWith(author)) name else "$author $name"
    }

    /**
     * Similarity of two names in 0..1: longest common subsequence over the
     * longer length, case- and width-insensitive. Also ranks existing tank
     * names against a suggestion ([TankPickerRows]).
     */
    fun similarity(a: String, b: String): Double {
        val x = EpisodeMarkers.normalizeWidth(a).lowercase()
        val y = EpisodeMarkers.normalizeWidth(b).lowercase()
        val longer = maxOf(x.length, y.length)
        return if (longer == 0) 1.0 else lcsLength(x, y).toDouble() / longer
    }

    /** [name] without its leading bracket blocks (`[Circle] Title` → `Title`), or [name] when nothing else is left. */
    fun withoutLeadingBlocks(name: String): String {
        val (_, rest) = leadingBlocks(name)
        return rest.trim().ifEmpty { name.trim() }
    }

    /** One title with its volume noise removed (step 1). */
    fun strip(title: String): String {
        val normalized = EpisodeMarkers.normalizeWidth(title)
        val unbracketed = trailingBlocksRemoved(leadingBlocks(normalized).second).ifBlank { normalized }
        val noMarkers = unbracketed
            .replace(EpisodeMarkers.CJK_EPISODE, " ")
            .replace(EpisodeMarkers.LATIN_EPISODE, " ")
            .replace(EpisodeMarkers.SUB_ORDER, " ")
        // A trailing bare number is the volume only when nothing else said so
        // ("Extra 01" yes; "Series 2020 Vol.1" keeps its 2020).
        val hadMarker = noMarkers != unbracketed
        return clean(if (hadMarker) noMarkers else noMarkers.replace(TRAILING_NUMBER, ""))
    }

    private class Item(val original: String, val clean: String) {
        val author: String? = leadingAuthor(original)
    }

    /** Step 3: the index of the title with the highest mean similarity to the others. */
    private fun centerIndex(cleans: List<String>): Int {
        val pool = cleans.take(MAX_CENTER_POOL)
        if (pool.size <= 2) return 0
        var best = 0
        var bestScore = -1.0
        for (i in pool.indices) {
            var sum = 0.0
            for (j in pool.indices) if (i != j) sum += similarity(pool[i], pool[j])
            if (sum > bestScore) {
                best = i
                bestScore = sum
            }
        }
        return best
    }

    /** Step 4: the titles close enough to [center], or all of them when that would be too few. */
    private fun coreGroup(items: List<Item>, center: Item): List<Item> {
        if (items.size <= 2) return items
        val close = items.filter { it === center || similarity(it.clean, center.clean) >= CORE_SIMILARITY }
        return if (close.size * 2 < items.size) items else close
    }

    /** Step 5: the longest substring of [center] that every title contains, trimmed. */
    private fun commonPart(cleans: List<String>, center: String): String {
        if (cleans.size == 1) return center.takeUnless { tooShort(it, center) }.orEmpty()
        val lowered = cleans.map { it.lowercase() }
        val c = center.lowercase()
        for (length in c.length downTo 1) {
            commonAtLength(center, c, lowered, length)?.let { return it }
        }
        return ""
    }

    /** The earliest [length]-long substring of [center] all of [lowered] share that trims to a name long enough; else null. */
    private fun commonAtLength(center: String, lowerCenter: String, lowered: List<String>, length: Int): String? =
        (0..lowerCenter.length - length).asSequence()
            .filter { start -> lowerCenter.substring(start, start + length).let { s -> lowered.all { s in it } } }
            .map { start -> trimToWholeWords(center, start, start + length) }
            .firstOrNull { !tooShort(it, center) }

    /**
     * [center]`[from, to)` without a Latin word cut in half at either end,
     * without unbalanced brackets, cleaned of separator residue.
     */
    private fun trimToWholeWords(center: String, from: Int, to: Int): String {
        var start = from
        var end = to
        if (start > 0 && isWordChar(center[start - 1])) {
            while (start < end && isWordChar(center[start])) start++
        }
        if (end < center.length && isWordChar(center[end])) {
            while (end > start && isWordChar(center[end - 1])) end--
        }
        return clean(balanced(center.substring(start, end)))
    }

    /** Cuts an unclosed opener (and what follows) off the end, and an unopened closer (and what precedes) off the start. */
    private fun balanced(s: String): String {
        var text = s
        var depth = 0
        var cutAfter = -1
        for ((i, ch) in text.withIndex()) {
            when (ch) {
                in OPENERS -> depth++
                in CLOSERS -> if (depth == 0) cutAfter = i else depth--
            }
        }
        if (cutAfter >= 0) text = text.substring(cutAfter + 1)
        depth = 0
        var openAt = -1
        for ((i, ch) in text.withIndex()) {
            when (ch) {
                in OPENERS -> {
                    if (depth == 0) openAt = i
                    depth++
                }
                in CLOSERS -> if (depth > 0) depth--
            }
        }
        return if (depth > 0 && openAt >= 0) text.substring(0, openAt) else text
    }

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() && c.code < CJK_START

    /**
     * Step 6. A part the center starts with is a main title however long the
     * subtitles after it are, so only the absolute minimum applies to it.
     */
    private fun tooShort(name: String, center: String): Boolean {
        val minimum = if (name.any { it.code >= CJK_START }) MIN_LENGTH else MIN_LATIN_LENGTH
        if (name.length < minimum) return true
        val isPrefix = center.startsWith(name, ignoreCase = true)
        return !isPrefix && name.length < center.length * MIN_CENTER_FRACTION
    }

    /** Step 7: the author block held by more than half of [items], in its most common spelling. */
    private fun majorityAuthor(items: List<Item>): String? {
        val groups = items.mapNotNull { it.author }.groupBy { authorKey(it) }
        val (_, spellings) = groups.maxByOrNull { it.value.size } ?: return null
        if (spellings.size * 2 <= items.size) return null
        return spellings.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
    }

    private fun authorKey(block: String): String =
        EpisodeMarkers.normalizeWidth(block).lowercase().replace(WHITESPACE, "")

    /** The first leading `[…]` / `【…】` block that is not a translation or release tag. */
    private fun leadingAuthor(title: String): String? =
        leadingBlocks(title.trim()).first.firstOrNull { block ->
            block.first() in SQUARE_OPENERS && !NOT_AN_AUTHOR.containsMatchIn(block) &&
                block.length > 2 && block.substring(1, block.length - 1).isNotBlank()
        }

    /** Leading bracket blocks (nesting-aware) and what follows them. */
    private fun leadingBlocks(s: String): Pair<List<String>, String> {
        val blocks = ArrayList<String>()
        var i = skipSpaces(s, 0)
        var close = matchingClose(s, i)
        while (close >= 0) {
            blocks.add(s.substring(i, close + 1))
            i = skipSpaces(s, close + 1)
            close = matchingClose(s, i)
        }
        return blocks to s.substring(i)
    }

    /** [s] without its trailing bracket blocks (nesting-aware). */
    private fun trailingBlocksRemoved(s: String): String {
        var end = s.trimEnd().length
        var open = matchingOpen(s, end - 1)
        while (open >= 0) {
            end = s.substring(0, open).trimEnd().length
            open = matchingOpen(s, end - 1)
        }
        return s.substring(0, end)
    }

    private fun skipSpaces(s: String, from: Int): Int {
        var i = from
        while (i < s.length && s[i].isWhitespace()) i++
        return i
    }

    /** Index of the closer matching an opener at [openAt]; -1 when [openAt] holds no opener or it never closes. */
    private fun matchingClose(s: String, openAt: Int): Int {
        if (openAt !in s.indices || s[openAt] !in OPENERS) return -1
        var depth = 0
        for (i in openAt until s.length) {
            when (s[i]) {
                in OPENERS -> depth++
                in CLOSERS -> if (--depth == 0) return i
            }
        }
        return -1
    }

    /** Index of the opener matching a closer at [closeAt]; -1 when [closeAt] holds no closer or it never opens. */
    private fun matchingOpen(s: String, closeAt: Int): Int {
        if (closeAt !in s.indices || s[closeAt] !in CLOSERS) return -1
        var depth = 0
        for (i in closeAt downTo 0) {
            when (s[i]) {
                in CLOSERS -> depth++
                in OPENERS -> if (--depth == 0) return i
            }
        }
        return -1
    }

    private fun clean(s: String): String = s
        .replace(EMPTY_BRACKETS, "")
        .replace(WHITESPACE, " ")
        .replace(EDGE_SEPARATORS, "")
        .trim()

    /** Longest common subsequence length, two rolling rows. */
    private fun lcsLength(a: String, b: String): Int {
        if (a.isEmpty() || b.isEmpty()) return 0
        var prev = IntArray(b.length + 1)
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            for (j in 1..b.length) {
                cur[j] = if (a[i - 1] == b[j - 1]) prev[j - 1] + 1 else maxOf(prev[j], cur[j - 1])
            }
            val t = prev
            prev = cur
            cur = t
        }
        return prev[b.length]
    }

    /** First code point of the CJK blocks (radicals onward); below it a letter is "Latin-like". */
    private const val CJK_START = 0x2E80
}
