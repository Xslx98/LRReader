package com.lanraragi.reader.tankoubon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TankTitleSortKeyTest {

    // Through the production sort (id == title), so every table below guards
    // the order users actually get, including the title/id tie-break.
    private fun sorted(vararg titles: String) = TankMemberOrderOps.sortByTitle(titles.toList()) { it }

    /** The parsed episode as plain text ("1", "24.5"), so assertions read as the number. */
    private fun episode(title: String) = TankTitleSortKey.parse(title).episode?.toPlainString()

    private fun firstNumber(title: String) = TankTitleSortKey.parse(title).firstNumber?.toPlainString()

    @Test
    fun rangesTakeTheirStart() {
        assertEquals(
            listOf("作品 1-5话", "作品 6~10话", "作品 11至15话", "作品 16–20话"),
            sorted("作品 11至15话", "作品 1-5话", "作品 16–20话", "作品 6~10话"),
        )
    }

    @Test
    fun chineseAndArabicEpisodesShareOneKey() {
        assertEquals("1", episode("第一回"))
        assertEquals("1", episode("第1话"))
        assertEquals("1", episode("第01话"))
        assertEquals("23", episode("第二十三章"))
        assertEquals("105", episode("第一百零五集"))
        assertEquals(
            listOf("第一回", "第2话", "第三章", "第4集", "第五期"),
            sorted("第4集", "第五期", "第2话", "第三章", "第一回"),
        )
    }

    @Test
    fun episodeNumbersCompareNumericallyNotLexically() {
        assertEquals(
            listOf("第1话", "第11话", "第111话"),
            sorted("第111话", "第11话", "第1话"),
        )
    }

    @Test
    fun unitWithoutMarkerAndMarkerWithoutUnit() {
        assertEquals("7", episode("7话 タイトル"))
        assertEquals("3", episode("第03"))
    }

    @Test
    fun latinMarkers() {
        assertEquals("3", episode("Title Vol.3"))
        assertEquals("12", episode("Title Ch 12"))
        assertEquals("4", episode("Chapter 4: Foo"))
        assertEquals("9", episode("EP9"))
        assertEquals("2", episode("Title #2"))
        assertEquals("5", episode("Episode 5"))
        assertEquals(
            listOf("T Ch.1", "T ch 2", "T #3", "T Vol.10"),
            sorted("T Vol.10", "T #3", "T ch 2", "T Ch.1"),
        )
    }

    @Test
    fun fullwidthIsNormalized() {
        assertEquals("12", episode("第１２话"))
        assertEquals("3", episode("Ｖｏｌ．３"))
        assertEquals("4", episode("＃４"))
    }

    @Test
    fun subOrderWithinAnEpisode() {
        assertEquals(
            listOf("第3话 上", "第3话（中）", "第3话 下", "第4话"),
            sorted("第4话", "第3话 下", "第3话 上", "第3话（中）"),
        )
        assertEquals(listOf("第2话 前篇", "第2话 后篇"), sorted("第2话 后篇", "第2话 前篇"))
        assertEquals(listOf("第2話 前編", "第2話 後編"), sorted("第2話 後編", "第2話 前編"))
        assertEquals(listOf("上篇", "中篇", "下篇"), sorted("下篇", "上篇", "中篇"))
    }

    @Test
    fun subOrderIgnoresOrdinaryCharacters() {
        // 地下 / 上海 are words, not markers.
        assertEquals(0, TankTitleSortKey.parse("第1话 地下室").subOrder)
        assertEquals(0, TankTitleSortKey.parse("第1话 上海").subOrder)
    }

    @Test
    fun extrasSortAfterEveryRegularMember() {
        assertEquals(
            listOf("第1话", "第2话", "第10话", "番外 第1话", "番外篇 2"),
            sorted("番外篇 2", "第10话", "番外 第1话", "第2话", "第1话"),
        )
    }

    @Test
    fun firstNumberFallbackWhenNoMarker() {
        assertNull(episode("Title 03"))
        assertEquals("3", firstNumber("Title 03"))
        assertEquals(listOf("Title 01", "Title 2", "Title 10"), sorted("Title 10", "Title 2", "Title 01"))
    }

    @Test
    fun markedAndUnmarkedNumbersShareThePrimaryAxis() {
        assertEquals(listOf("第1话", "Title 2", "第3话"), sorted("第3话", "Title 2", "第1话"))
    }

    @Test
    fun titlesWithoutNumbersFollowNumberedOnesInNaturalOrder() {
        assertEquals(listOf("第1话", "Alpha", "beta", "Gamma"), sorted("Gamma", "beta", "第1话", "Alpha"))
    }

    @Test
    fun naturalCompareIsNumericAndCaseInsensitive() {
        assertTrue(TankTitleSortKey.compareNatural("a2", "a10") < 0)
        assertEquals(0, TankTitleSortKey.compareNatural("a02", "a2"))
        assertTrue(TankTitleSortKey.compareNatural("abc", "abd") < 0)
        assertEquals(0, TankTitleSortKey.parse("ABC").natural.compareTo(TankTitleSortKey.parse("abc").natural))
    }

    @Test
    fun equalKeysAreOrderedByTitleForDeterminism() {
        assertEquals(sorted("第1话", "第一回"), sorted("第一回", "第1话"))
    }

    @Test
    fun decimalEpisodesCompareAsRealNumbers() {
        assertEquals("25.5", episode("作品 25.5话"))
        assertEquals("25.5", episode("作品 第25.5话"))
        assertEquals("24.5", episode("Title Ch.24.5"))
        assertEquals(
            listOf("作品 第25话", "作品 第25.5话", "作品 第25.6话", "作品 第26话"),
            sorted("作品 第25.6话", "作品 第26话", "作品 第25.5话", "作品 第25话"),
        )
        assertEquals(
            listOf("作品 25话", "作品 25.5话", "作品 25.6话", "作品 26话"),
            sorted("作品 26话", "作品 25.6话", "作品 25话", "作品 25.5话"),
        )
        assertEquals(
            listOf("T Ch 24", "T Ch 24.5", "T Ch 25"),
            sorted("T Ch 25", "T Ch 24.5", "T Ch 24"),
        )
    }

    @Test
    fun aSuffixedEpisodeSitsBetweenItsEpisodeAndTheNextDecimal() {
        assertEquals(
            listOf("作品 24话", "作品 24话加笔", "作品 24.5话", "作品 24.6话"),
            sorted("作品 24.6话", "作品 24话加笔", "作品 24.5话", "作品 24话"),
        )
        assertEquals(
            listOf("第24话", "第24话加笔", "第24.5话", "第24.6话"),
            sorted("第24.5话", "第24.6话", "第24话加笔", "第24话"),
        )
    }

    @Test
    fun thePlainEpisodeLeadsItsVariantsWhateverTheGroupOrForm() {
        // Members from different groups or naming forms: the tail after the
        // marker decides inside one episode, not the prefix.
        assertEquals(
            listOf("[B汉化] 作品 第24话", "[A汉化] 作品 第24话加笔", "[A汉化] 作品 第24.5话"),
            sorted("[A汉化] 作品 第24.5话", "[A汉化] 作品 第24话加笔", "[B汉化] 作品 第24话"),
        )
        assertEquals(listOf("作品 第24话", "作品 24话加笔"), sorted("作品 24话加笔", "作品 第24话"))
        // Bracket blocks after the marker are not a variant.
        assertEquals(
            listOf("作品 第24话 [中国翻訳]", "作品 第24话加笔 [DL版]"),
            sorted("作品 第24话加笔 [DL版]", "作品 第24话 [中国翻訳]"),
        )
    }

    @Test
    fun decimalsCompareByValueNotByDigits() {
        // 25.9 > 25.10 (= 25.1) as real numbers; equal values tie down to the title.
        assertEquals(listOf("第25.10话", "第25.9话"), sorted("第25.9话", "第25.10话"))
        assertEquals("25.5", episode("第25.50话"))
        assertEquals(listOf("第25.5话", "第25.50话"), sorted("第25.50话", "第25.5话"))
    }

    @Test
    fun duplicateDecimalEpisodesKeepADeterministicOrder() {
        assertEquals(listOf("第25.5话", "第25.6话 A", "第25.6话 B"), sorted("第25.6话 B", "第25.5话", "第25.6话 A"))
    }

    @Test
    fun firstNumberFallbackTakesOneDecimalButNotADottedDate() {
        assertEquals(listOf("Title 25", "Title 25.5", "Title 26"), sorted("Title 26", "Title 25.5", "Title 25"))
        assertEquals("2023", firstNumber("Event 2023.5.1"))
        assertEquals(listOf("Event 2023.5.1", "Event 2023.10.1"), sorted("Event 2023.10.1", "Event 2023.5.1"))
    }

    @Test
    fun aYearAndMonthIsNotADecimal() {
        // 2023.10 is October, not 2023.1.
        assertEquals("2023", episode("刊 2023.10期"))
        assertEquals(listOf("刊 2023.5期", "刊 2023.10期"), sorted("刊 2023.10期", "刊 2023.5期"))
        assertEquals("2023", firstNumber("Event 2023.10"))
        assertEquals(listOf("Event 2023.9", "Event 2023.10"), sorted("Event 2023.10", "Event 2023.9"))
    }
}
