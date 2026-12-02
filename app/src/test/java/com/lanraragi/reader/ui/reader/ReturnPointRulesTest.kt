package com.lanraragi.reader.ui.reader

import com.lanraragi.reader.ui.reader.ReaderReturnPoint.Companion.NOT_LANDED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A jump from page a to page b offers a way back to a until the reader turns
 * a page away from b.
 */
class ReturnPointRulesTest {

    private fun jump(point: ReaderReturnPoint?, first: Int, target: Int, last: Int = first, fraction: Float = 0f) =
        ReturnPointRules.afterJump(point, first, last, fraction, target)

    private fun shown(point: ReaderReturnPoint?, first: Int, size: Int = 100) =
        ReturnPointRules.afterPagesShown(point, first, size)

    @Test
    fun `a jump offers its start page until the page after the landing`() {
        var point = jump(null, first = 11, target = 199)
        assertEquals(ReaderReturnPoint(11, 0f), point)

        point = shown(point, 199, size = 540)
        assertEquals("the landing report keeps it", ReaderReturnPoint(11, 0f, landed = 199), point)
        point = shown(point, 199, size = 540)
        assertEquals("a repeated report of the landing page keeps it", 199, point?.landed)

        assertNull("turning a page drops it", shown(point, 200, size = 540))
    }

    @Test
    fun `turning back from the landing page drops it too`() {
        val landed = shown(jump(null, first = 50, target = 10), 10)
        assertNull(shown(landed, 9))
    }

    @Test
    fun `a spread lands on its first page and keeps the point while it stays`() {
        // The slider let go on page 31, the second page of the 30-31 spread.
        var point = jump(null, first = 4, last = 5, target = 31)
        point = shown(point, 30)
        assertEquals(30, point?.landed)
        assertEquals(4, shown(point, 30)?.page0)
    }

    @Test
    fun `a target already on screen is no jump`() {
        assertNull(jump(null, first = 4, last = 5, target = 5))
        assertNull(jump(null, first = 4, target = 4))
        val point = ReaderReturnPoint(80, 0f, landed = 4)
        assertEquals("and leaves an earlier jump's point alone", point, jump(point, first = 4, last = 5, target = 5))
    }

    @Test
    fun `each jump replaces the point with its own start page`() {
        val first = shown(jump(null, first = 0, target = 100), 100)
        val second = jump(first, first = 100, target = 300)
        assertEquals(ReaderReturnPoint(100, 0f), second)
    }

    @Test
    fun `the scroll position within the start page comes along`() {
        assertEquals(0.4f, jump(null, first = 7, target = 70, fraction = 0.4f)!!.fraction, 0f)
    }

    @Test
    fun `no page on screen neither records nor ends anything`() {
        val point = ReaderReturnPoint(3, 0f, landed = 60)
        assertNull("no start page to come back to", jump(null, first = -1, target = 60))
        assertEquals(point, jump(point, first = -1, target = 60))
        assertEquals("a transient invalid index is no page turn", point, shown(point, -1))
        assertEquals(NOT_LANDED, shown(ReaderReturnPoint(3, 0f), -1)?.landed)
    }

    @Test
    fun `a landing on the start page itself leaves nothing to go back to`() {
        assertNull(shown(ReaderReturnPoint(12, 0f), 12))
    }

    @Test
    fun `a start page past the end of a shrunken book is dropped`() {
        assertNull(shown(ReaderReturnPoint(90, 0f, landed = 10), 10, size = 80))
        // A size not known yet (0) says nothing.
        assertEquals(10, shown(ReaderReturnPoint(90, 0f, landed = 10), 10, size = 0)?.landed)
    }
}
