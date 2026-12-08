package com.lanraragi.reader.ui.reader

import com.lanraragi.framework.lib.glgallery.ScrollPosition
import com.lanraragi.reader.ui.reader.ReaderReturnPoint.Companion.NOT_LANDED
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * A jump from page a to page b offers a way back to a until the reader turns
 * a page away from b.
 */
class ReturnPointRulesTest {

    private fun jump(
        point: ReaderReturnPoint?,
        first: Int,
        target: Int,
        last: Int = first,
        fraction: Float = 0f,
        framePage: Int = first,
    ) = ReturnPointRules.afterJump(point, first, last, ScrollPosition(framePage, fraction), target)

    private fun landed(point: ReaderReturnPoint?, first: Int, last: Int = first, size: Int = 100) =
        ReturnPointRules.afterLanded(point, first, last, size)

    private fun shown(
        point: ReaderReturnPoint?,
        first: Int,
        last: Int = first,
        size: Int = 100,
        awaitingLanding: Boolean = false,
    ) = ReturnPointRules.afterPagesShown(point, first, last, size, awaitingLanding)

    @Test
    fun `a jump offers its start page until the page after the landing`() {
        var point = jump(null, first = 11, target = 199)
        assertEquals(ReaderReturnPoint(11, 0f), point)

        point = landed(point, 199, size = 540)
        assertEquals("the landing report keeps it", ReaderReturnPoint(11, 0f, landed = 199), point)
        point = shown(point, 199, size = 540)
        assertEquals("a report of the landing page keeps it", 199, point?.landed)

        assertNull("turning a page drops it", shown(point, 200, size = 540))
    }

    @Test
    fun `the way back keeps the scroll position of the page it leaves`() {
        assertEquals(ReaderReturnPoint(11, 0.4f), jump(null, first = 11, target = 199, fraction = 0.4f))
    }

    @Test
    fun `the way back is the latest frame's page when the reports trail it`() {
        // The reports still say page 11; the last frame is already on page 12.
        assertEquals(ReaderReturnPoint(12, 0.4f), jump(null, first = 11, target = 199, fraction = 0.4f, framePage = 12))
    }

    @Test
    fun `a target on the latest frame's page is no jump, whatever the reports say`() {
        assertNull(jump(null, first = 11, target = 12, framePage = 12))
        assertEquals(
            "the reported page is no longer on screen",
            ReaderReturnPoint(12, 0f),
            jump(null, first = 11, target = 11, framePage = 12),
        )
    }

    @Test
    fun `an earlier jump's point stays when the target is on the latest frame's page`() {
        val point = ReaderReturnPoint(80, 0f, landed = 11)
        assertEquals(point, jump(point, first = 11, target = 12, framePage = 12))
    }

    @Test
    fun `a reported spread counts while the frame still starts on it`() {
        assertNull(jump(null, first = 30, last = 31, target = 31, framePage = 30))
        assertEquals(
            "the frame moved past the spread",
            ReaderReturnPoint(32, 0f),
            jump(null, first = 30, last = 31, target = 31, framePage = 32),
        )
        assertEquals(
            "the frame turned back before the spread",
            ReaderReturnPoint(28, 0f),
            jump(null, first = 30, last = 31, target = 30, framePage = 28),
        )
    }

    @Test
    fun `with no frame yet the reports decide`() {
        assertNull(ReturnPointRules.afterJump(null, 11, 11, ScrollPosition.NONE, 11))
        assertEquals(ReaderReturnPoint(11, 0f), ReturnPointRules.afterJump(null, 11, 11, ScrollPosition.NONE, 199))
    }

    @Test
    fun `turning back from the landing page drops it too`() {
        val point = landed(jump(null, first = 50, target = 10), 10)
        assertNull(shown(point, 9))
    }

    @Test
    fun `a spread lands on its pages and keeps the point while they stay`() {
        // The slider let go on page 31, the second page of the 30-31 spread.
        var point = landed(jump(null, first = 4, last = 5, target = 31), 30, 31)
        assertEquals(ReaderReturnPoint(4, 0f, landed = 30, landedLast = 31), point)
        point = shown(point, 30, 31)
        assertEquals(4, point?.page0)
        assertNull("the next spread is a page turn", shown(point, 32, 33))
    }

    @Test
    fun `a page report from before the landing is not the landing`() {
        // A page turn queued just before the slider let go reports page 12.
        var point = jump(null, first = 11, target = 199)
        point = shown(point, 12, size = 540, awaitingLanding = true)
        assertEquals(ReaderReturnPoint(11, 0f), point)

        point = landed(point, 199, size = 540)
        assertEquals("the real landing still offers the way back", 199, point?.landed)
    }

    @Test
    fun `a jump the layout clamps back to where it left offers nothing`() {
        // Vertical mode at the end of the book: the top page stays 97.
        assertNull(landed(jump(null, first = 97, target = 99), 97))
    }

    @Test
    fun `the landing laid out again is no page turn`() {
        // Landscape-only spreads: a rotation pairs page 12 with 11.
        var point = landed(jump(null, first = 3, target = 12), 12)
        point = shown(point, 11, 12)
        assertEquals(ReaderReturnPoint(3, 0f, landed = 11, landedLast = 12), point)
        // And back to single pages.
        point = shown(point, 12)
        assertEquals(12, point?.landed)
        assertNull("then a turn still drops it", shown(point, 13))
    }

    @Test
    fun `a relayout that brings the start page on screen ends the offer`() {
        val point = landed(jump(null, first = 11, target = 12, last = 11), 12)
        assertNull(shown(point, 11, 12))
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
        val first = landed(jump(null, first = 0, target = 100), 100)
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
        assertEquals(NOT_LANDED, landed(ReaderReturnPoint(3, 0f), -1)?.landed)
    }

    @Test
    fun `a point restored before its landing lands on the first report`() {
        val restored = ReaderReturnPoint(11, 0f)
        assertEquals(199, shown(restored, 199, awaitingLanding = false)?.landed)
        assertNull("a landing on the start page itself leaves nothing", shown(restored, 11, awaitingLanding = false))
    }

    @Test
    fun `a start page past the end of a shrunken book is dropped`() {
        assertNull(shown(ReaderReturnPoint(90, 0f, landed = 10), 10, size = 80))
        assertNull(landed(ReaderReturnPoint(90, 0f), 10, size = 80))
        // A size not known yet (0) says nothing.
        assertEquals(10, shown(ReaderReturnPoint(90, 0f, landed = 10), 10, size = 0)?.landed)
    }
}
