package com.lanraragi.reader.tankoubon

import java.math.BigDecimal

/**
 * The episode / volume / chapter markers a tank member title may carry,
 * shared by member sorting ([TankTitleSortKey]) and name suggestion
 * ([TankNameSuggester]) so the two never drift. One place to teach the
 * app a new pattern.
 */
object EpisodeMarkers {

    internal const val UNITS = "话話回卷章集期"
    internal const val RANGE = "[-~～–—至]"

    /**
     * An Arabic number with its dotted tail: `25`, `25.5`, `2023.5.1`. One
     * pattern for every marker so a decimal episode is never cut at its dot
     * (`25.5话` read as `5话`); [numberValue] decides what the dots mean.
     */
    const val ARABIC = "[0-9]+(?:\\.[0-9]+)*"

    internal val NUMERAL = "$ARABIC|[${ChineseNumeral.ALPHABET}]+"

    /** 第N话 / 第N / N话 / 24.5话, Chinese or Arabic numerals, optional range. Groups 1/2 = the leading numeral. */
    val CJK_EPISODE = Regex(
        "第\\s*($NUMERAL)(?:\\s*$RANGE\\s*(?:$NUMERAL))?\\s*[$UNITS]?" +
            "|($NUMERAL)(?:\\s*$RANGE\\s*(?:$NUMERAL))?\\s*[$UNITS]"
    )

    /** Vol 3 / Ch.03 / Ch 24.5 / Chapter 3 / Ep3 / Episode 3 / #3. Group 1 = the number. */
    val LATIN_EPISODE = Regex(
        "(?:\\b(?:vol|volume|ch|chapter|ep|episode)\\.?\\s*|#\\s*)($ARABIC)",
        RegexOption.IGNORE_CASE,
    )

    /** 上/中/下 as a marker (bracketed / spaced / at the end / with 篇編部), 前篇/后篇. Groups 1/2 = the marker. */
    val SUB_ORDER = Regex(
        "(?:^|[\\s（(\\[【・·\\-—])([上中下])(?:[篇編部])?(?=$|[\\s）)\\]】・·\\-—])" +
            "|([前后後])[篇編]"
    )

    const val EXTRA_MARKER = "番外"

    /** Fullwidth digits / letters / `＃` / `．` / space → ASCII so width never matters. */
    fun normalizeWidth(s: String): String = buildString(s.length) {
        for (c in s) {
            append(
                when (c) {
                    in '０'..'９' -> '0' + (c - '０')
                    in 'Ａ'..'Ｚ' -> 'A' + (c - 'Ａ')
                    in 'ａ'..'ｚ' -> 'a' + (c - 'ａ')
                    '＃' -> '#'
                    '．' -> '.'
                    '　' -> ' '
                    else -> c
                }
            )
        }
    }

    /**
     * Arabic or Chinese numeral → its real value, trailing zeros stripped
     * (`01` → 1, `25.50` → 25.5, `十` → 10), so one value has one form.
     *
     * One dot is a decimal episode (`25.5`) unless the integer part has four
     * or more digits: `2023.10` is a year and month, not 2023.1. More dots
     * are not one number (`2023.5.1`, a version) either. In both cases only
     * the leading integer counts and the title tie-break orders the rest.
     */
    fun numberValue(raw: String): BigDecimal? {
        val chinese = ChineseNumeral.parse(raw)
        val value = chinese?.toBigDecimal() ?: run {
            val parts = raw.split('.')
            val decimal = parts.size == 2 && parts[0].trimStart('0').length < YEAR_DIGITS
            (if (decimal) raw else parts[0]).toBigDecimalOrNull()
        }
        return value?.stripTrailingZeros()
    }

    /** An integer part this long before a dot is a year (`2023.10`), not an episode. */
    private const val YEAR_DIGITS = 4
}
