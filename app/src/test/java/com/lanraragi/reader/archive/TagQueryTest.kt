package com.lanraragi.reader.archive

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The expected forms were checked against a LANraragi 0.9.82 server:
 * `artist:two words$` finds the tag, `artist:"two words$"` finds nothing.
 */
class TagQueryTest {

    @Test
    fun `a tag becomes one exact term, quotes never inside it`() {
        assertEquals("artist:two words$", TagQuery.exact("artist:two words"))
        assertEquals("artist:oneword$", TagQuery.exact("artist:oneword"))
        assertEquals("artist:re:zero$", TagQuery.exact(" artist:re:zero "))
    }

    @Test
    fun `a bare tag is searched bare`() {
        assertEquals("full color$", TagQuery.exact("full color"))
    }

    @Test
    fun `a tag the server cannot match exactly falls back to its prefix`() {
        for (tag in listOf("artist:a_b", "series:100%", "group:[x]", "other:a^b", "other:a\\b")) {
            assertEquals(tag, TagQuery.exact(tag))
        }
    }

    @Test
    fun `a leading minus is quoted, or it would exclude the tag`() {
        assertEquals("\"-273\"$", TagQuery.exact("-273"))
        // Quotes mean exact, which `_` cannot be: the bare term still finds it.
        assertEquals("_-", TagQuery.exact("-_-"))
    }

    @Test
    fun `an empty tag stays the empty query`() {
        assertEquals("", TagQuery.exact(" "))
    }

    @Test
    fun `names drop the query marks`() {
        assertEquals("artist:two words", TagQuery.readable("artist:two words$"))
        assertEquals("-273", TagQuery.readable("\"-273\"$"))
        assertEquals("artist:a, female:b", TagQuery.readable("artist:a$, female:b$"))
        assertEquals("plain words", TagQuery.readable("plain words"))
    }
}
