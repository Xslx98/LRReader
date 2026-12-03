package com.lanraragi.reader.tankoubon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** [TankNameSuggester] (spec 2026-09-22 §9): the name box pre-fill for create-from-selection. */
class TankNameSuggesterTest {

    private fun suggest(vararg titles: String) = TankNameSuggester.suggest(titles.toList())

    // ---- episode markers stripped, common prefix kept ----

    @Test
    fun aLongerMatchThatTrimsTooShortGivesWayToAShorterWholeWordOne() {
        // "abcdefghij Zo" is the longest shared run but trims to "Zo"; "Light Novel" is the name.
        assertEquals("Light Novel", suggest("Light Novel Qabcdefghij Zo", "Light Novel Rabcdefghij Zo"))
    }

    @Test
    fun cjkEpisodeSeries() {
        assertEquals("小说", suggest("小说 第一回", "小说 第2话", "小说 第三章"))
        assertEquals("连载", suggest("连载 第1话", "连载 第11话", "连载 第111话"))
        assertEquals("合集", suggest("合集 1-5话", "合集 6~10话", "合集 11至15话"))
    }

    @Test
    fun decimalEpisodesAreStrippedWhole() {
        // A decimal episode leaves no "25." behind.
        assertEquals("作品", TankNameSuggester.strip("作品 25.5话"))
        assertEquals("作品", TankNameSuggester.strip("作品 第24.6話"))
        assertEquals("作品", TankNameSuggester.strip("作品 24.5"))
        assertEquals("连载", suggest("连载 第24话", "连载 第24.5话", "连载 24.6话"))
    }

    @Test
    fun latinEpisodeSeries() {
        assertEquals("Series", suggest("Series Vol.1", "Series Vol.2", "Series Vol.10"))
        assertEquals("Series", suggest("Series Ch 3", "Series #4", "Series EP5"))
    }

    @Test
    fun subOrderAndExtraMarkers() {
        assertEquals("长篇", suggest("长篇 第3话 上", "长篇 第3话 下", "长篇 第3话（中）"))
        assertEquals("长篇", suggest("长篇 第4话 前篇", "长篇 第4话 后篇"))
        // 番外 is a kind, not an ordinal: it stays, and the majority fallback picks it.
        assertEquals("番外", suggest("番外 第1话", "番外篇 2", "番外 第3话"))
    }

    @Test
    fun trailingBareNumbersAreEpisodes() {
        assertEquals("Extra", suggest("Extra 01", "Extra 2", "Extra 10"))
        assertEquals("Alpha", suggest("Alpha 1", "Alpha 2"))
        assertEquals("Alpha", suggest("Alpha １", "Alpha ２"))
    }

    @Test
    fun numbersInTheMiddleStay() {
        assertEquals("Series 2020", suggest("Series 2020 Vol.1", "Series 2020 Vol.2"))
    }

    // ---- brackets ----

    @Test
    fun leadingAndTrailingBracketBlocksAreStripped() {
        // The circle / artist block stays in front (owner decision 2026-11-29); the event block goes.
        assertEquals("[作者] 作品名", suggest("(C99) [作者] 作品名 第1话 (中文)", "(C99) [作者] 作品名 第2话 (中文)"))
        // A translation group is not an author.
        assertEquals("作品名", suggest("[汉化组] 作品名 [DL版]", "[汉化组] 作品名 第2话 [DL版]"))
    }

    @Test
    fun middleBracketBlocksParticipate() {
        assertEquals("作品名 (完全版)", suggest("作品名 (完全版) 上", "作品名 (完全版) 下"))
    }

    @Test
    fun allBracketTitlesFallBackToUnstripped() {
        assertEquals("[作者]", suggest("[作者]", "[作者]"))
    }

    // ---- prefix + suffix sandwich ----

    @Test
    fun commonPrefixAndSuffixAroundTheMarker() {
        assertEquals("作品名 完全版", suggest("作品名 第1话 完全版", "作品名 第2话 完全版"))
        assertEquals("作品名", suggest("作品名 后篇 (汉化组A)", "作品名 前篇 (汉化组B)"))
    }

    @Test
    fun residueSeparatorsAreCleaned() {
        assertEquals("作品名", suggest("作品名 - 第1话", "作品名 - 第2话"))
        assertEquals("作品名", suggest("作品名・上", "作品名・下"))
        assertEquals("作品名", suggest("作品名 ()", "作品名 第2话"))
    }

    // ---- fallback: majority tokens ----

    @Test
    fun noCommonPrefixFallsBackToMajorityTokens() {
        assertEquals("作者X", suggest("Alpha 作者X", "Beta 作者X", "Gamma 作者X"))
        assertEquals("Season", suggest("One Season 1", "Two Season 2", "Three Other 3"))
    }

    @Test
    fun majorityTokensIgnoreShortAndNumericOnes() {
        // No usable shared token: the first title as given is the starting point.
        assertEquals("A 1", suggest("A 1", "B 1", "C 1"))
    }

    // ---- edge cases ----

    @Test
    fun singleTitleIsItsStrippedForm() {
        assertEquals("小说", suggest("小说 第一回"))
        assertEquals("Alpha", suggest("Alpha"))
    }

    @Test
    fun emptyTitlesGiveNothing() {
        assertNull(suggest())
        assertNull(suggest("", "  "))
    }

    @Test
    fun unrelatedTitlesFallBackToTheFirstTitleStripped() {
        assertEquals("Alpha", suggest("Alpha", "Gamma", "beta"))
        assertEquals("甲作品", suggest("[A社] 甲作品 第3卷", "乙故事", "丙传说"))
        // A blank first title is skipped (the center of unrelated titles is the earliest).
        assertEquals("Gamma", suggest(" ", "Gamma", "beta"))
    }

    @Test
    fun fallbackKeepsTheFirstTitleWhenStrippingLeavesTooLittle() {
        assertEquals("第1话", suggest("第1话", "第2话"))
        // One shared character is too short to be a name; the first title is kept whole.
        assertEquals("小 第1话", suggest("小 第1话", "小 第2话"))
    }

    // ---- similarity: titles without spaces, outliers, the center ----

    @Test
    fun cjkTitlesWithoutSpacesShareTheirCommonPart() {
        assertEquals("魔法少女の", suggest("魔法少女の日常", "魔法少女の休日", "魔法少女の放課後"))
        assertEquals("某某物语", suggest("某某物语第1话", "某某物语第2话", "某某物语第3话"))
    }

    @Test
    fun aFixedMainTitleWithChangingSubtitlesKeepsTheMainTitle() {
        assertEquals(
            "魔法少女まどか",
            suggest("魔法少女まどか 第1話 始まりの日", "魔法少女まどか 第2話 夢の中で", "魔法少女まどか 第3話 もう何も怖くない"),
        )
        // Subtitles much longer than the main title: nobody is an outlier, the main title still wins.
        assertEquals(
            "Saga",
            suggest(
                "Saga Ch.1 The Very Long Beginning Of Everything",
                "Saga Ch.2 Another Extremely Long Subtitle Here",
                "Saga Ch.3 Yet One More Lengthy Subtitle Text",
            ),
        )
    }

    @Test
    fun anOutlierDoesNotSpoilTheName() {
        assertEquals("长篇连载", suggest("长篇连载 第1话", "长篇连载 第2话", "完全不同的番外故事", "长篇连载 第3话"))
    }

    @Test
    fun theCenterNotTheFirstTitleIsTheFallback() {
        // No shared part long enough; the title closest to the others is used, whatever the order.
        assertEquals("Kappa", suggest("Zeta", "Kappa", "Kappb"))
    }

    @Test
    fun latinCommonPartIsTrimmedToWholeWords() {
        assertEquals("Grand", suggest("Grand Hotel", "Grand Hostel"))
    }

    // ---- circle / artist block ----

    @Test
    fun nestedCircleArtistBlockIsKeptAsWritten() {
        assertEquals(
            "[社团 (作者)] 作品名",
            suggest("(C99) [社团 (作者)] 作品名 1 [中国翻訳] [DL版]", "(C100) [社团 (作者)] 作品名 2 [中国翻訳]"),
        )
    }

    @Test
    fun authorNeedsMoreThanHalfOfTheCoreTitles() {
        assertEquals("[A] 作品名", suggest("[A] 作品名 第1话", "[A] 作品名 第2话", "[B] 作品名 第3话"))
        assertEquals("作品名", suggest("[A] 作品名 第1话", "[B] 作品名 第2话"))
        // Width and spacing do not split the vote; the most common spelling is used.
        assertEquals("[Ａ 社] 作品名", suggest("[Ａ 社] 作品名 第1话", "[Ａ 社] 作品名 第2话", "[A社] 作品名 第3话"))
    }

    @Test
    fun singleTitleKeepsItsAuthor() {
        assertEquals("[作者] 小说", suggest("[作者] 小说 第一回 [中国翻訳]"))
    }

    // ---- similarity helpers ----

    @Test
    fun similarityIsCaseAndWidthInsensitive() {
        assertEquals(1.0, TankNameSuggester.similarity("Ａbc", "abC"), 0.0)
        assertEquals(0.0, TankNameSuggester.similarity("abc", "xyz"), 0.0)
        assertEquals(0.5, TankNameSuggester.similarity("abcd", "ab"), 0.0)
    }

    @Test
    fun withoutLeadingBlocksDropsCircleAndEvent() {
        assertEquals("作品名", TankNameSuggester.withoutLeadingBlocks("(C99) [社团 (作者)] 作品名"))
        assertEquals("[作者]", TankNameSuggester.withoutLeadingBlocks("[作者]"))
    }
}
