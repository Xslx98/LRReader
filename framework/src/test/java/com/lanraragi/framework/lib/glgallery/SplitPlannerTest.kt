package com.lanraragi.framework.lib.glgallery

import com.lanraragi.framework.util.minAllocatedBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Which turns a book of wide and portrait pages reads as, in reading order. */
class SplitPlannerTest {

    private class Book(vararg aspects: Float) : SplitPlanner.Pages {
        val aspects = aspects
        val animated = BooleanArray(aspects.size)
        val unsplit = BooleanArray(aspects.size)
        override fun pageCount(): Int = aspects.size
        override fun pageAspect(index: Int): Float = aspects[index]
        override fun isAnimated(index: Int): Boolean = animated[index]
        override fun isUnsplit(index: Int): Boolean = unsplit[index]
    }

    private val planner = SplitPlanner()

    /** Every turn from the landing on page 0 to the end, as "page" or "page.half". */
    private fun walkForward(book: Book): String {
        val turns = ArrayList<String>()
        var s = planner.landing(book, 0)
        while (!s.isNone) {
            turns += s.toString()
            s = planner.after(book, s)
        }
        return turns.joinToString(" ")
    }

    private fun walkBackward(book: Book): String {
        val turns = ArrayList<String>()
        var s = planner.before(book, Segment.of(book.pageCount(), GalleryView.HALF_WHOLE))
        while (!s.isNone) {
            turns += s.toString()
            s = planner.before(book, s)
        }
        return turns.reversed().joinToString(" ")
    }

    @Test
    fun `a wide page reads as two turns, every other page as one`() {
        val book = Book(P, W, P, W, W, P)
        assertEquals("0 1.1 1.2 2 3.1 3.2 4.1 4.2 5", walkForward(book))
        assertEquals("walking back meets the same turns", walkForward(book), walkBackward(book))
    }

    @Test
    fun `wide first and last pages split too`() {
        assertEquals("0.1 0.2 1 2.1 2.2", walkForward(Book(W, P, W)))
        assertEquals("0.1 0.2", walkForward(Book(W)))
        assertEquals("0", walkForward(Book(P)))
        assertEquals("0.1 0.2", walkBackward(Book(W)))
    }

    @Test
    fun `back from a page lands on the second half of a wide page before it`() {
        val book = Book(W, P)
        assertEquals("0.2", planner.before(book, Segment.of(1, GalleryView.HALF_WHOLE)).toString())
        assertEquals("0.1", planner.before(book, Segment.of(0, GalleryView.HALF_SECOND)).toString())
        assertTrue(planner.before(book, Segment.of(0, GalleryView.HALF_FIRST)).isNone)
        assertTrue("past the end", planner.after(book, Segment.of(1, GalleryView.HALF_WHOLE)).isNone)
    }

    @Test
    fun `only an aspect strictly above the threshold splits, an unknown one never`() {
        val book = Book(1.15f, 1.151f, SpreadPlanner.UNKNOWN_ASPECT, 1.0f)
        assertEquals("0 1.1 1.2 2 3", walkForward(book))
    }

    @Test
    fun `an animated page or one the reader unsplit stays whole`() {
        val book = Book(W, W, W)
        book.animated[0] = true
        book.unsplit[2] = true
        assertEquals("0 1.1 1.2 2", walkForward(book))
        assertFalse(planner.isWide(book, 0))
        assertTrue("unsplit is still wide", planner.isWide(book, 2))
        assertFalse(planner.shouldSplit(book, 2))
    }

    @Test
    fun `before undoes after`() {
        val book = Book(P, W, W, P, W)
        var s = planner.landing(book, 0)
        while (true) {
            val next = planner.after(book, s)
            if (next.isNone) break
            assertEquals("before(after($s))", s, planner.before(book, next))
            s = next
        }
    }

    @Test
    fun `landing is the first half, out of range is none`() {
        val book = Book(P, W)
        assertEquals("1.1", planner.landing(book, 1).toString())
        assertEquals("0", planner.landing(book, 0).toString())
        assertTrue(planner.landing(book, 2).isNone)
        assertTrue(planner.landing(book, -1).isNone)
    }

    @Test
    fun `planning allocates nothing`() {
        val book = Book(P, W, W, P, W, P, P, W)
        fun walk() {
            var s = planner.landing(book, 0)
            while (!s.isNone) s = planner.after(book, s)
            s = planner.before(book, Segment.of(book.pageCount(), GalleryView.HALF_WHOLE))
            while (!s.isNone) s = planner.before(book, s)
        }
        walk()
        assertEquals(0L, minAllocatedBytes(5) { repeat(100) { walk() } })
    }

    private companion object {
        const val P = 0.7f
        const val W = 1.4f
    }
}
