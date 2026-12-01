package com.lanraragi.reader.archive

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * [LRRUtils.extractTitle]: the bracketed prefix and suffix and a trailing
 * chapter range come off. Pins what the title patterns match, which their
 * possessive form (CodeQL #10) must not change.
 */
class LRRUtilsTitleTest {

    @Test
    fun bracketedPrefixAndSuffixAreRemoved() {
        assertEquals("Title", LRRUtils.extractTitle("(C99) [Circle (Artist)] Title (Series) [English] {Scan}"))
        assertEquals("Title", LRRUtils.extractTitle("~Note~ [Group]   Title ~extra~"))
    }

    @Test
    fun aTrailingChapterRangeIsRemoved() {
        assertEquals("Title", LRRUtils.extractTitle("[Artist] Title ch. 1-23 [English]"))
        assertEquals("Title", LRRUtils.extractTitle("Title Ch.4"))
    }

    @Test
    fun onlyTheRomajiBeforeAPipeIsKept() {
        assertEquals("Romaji ", LRRUtils.extractTitle("[Artist] Romaji | English [Digital]"))
    }

    @Test
    fun aTitleWithoutDecorationIsUnchanged() {
        assertEquals("Plain Title", LRRUtils.extractTitle("Plain Title"))
    }

    @Test
    fun spacesInsideTheTitleStay() {
        assertEquals("a   b", LRRUtils.extractTitle("a   b   [x]  "))
    }
}
