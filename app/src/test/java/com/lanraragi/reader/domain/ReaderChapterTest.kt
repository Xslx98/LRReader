package com.lanraragi.reader.domain

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderChapterTest {

    private val member = ReaderChapter("member", page0 = 10, pageCount = 20)

    @Test
    fun `a page is counted from the start of the tank member holding it`() {
        assertEquals(1, member.pageInside(10))
        assertEquals(7, member.pageInside(16))
        assertEquals(20, member.pageInside(29))
    }

    @Test
    fun `a page before or after the member is not inside it`() {
        assertEquals(0, member.pageInside(9))
        assertEquals(0, member.pageInside(30))
    }

    @Test
    fun `a chapter has no pages of its own, so no page is inside it`() {
        assertEquals(0, ReaderChapter("chapter", page0 = 10, depth = 1).pageInside(10))
    }
}
