package com.lanraragi.reader.reading

import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * [ScrollFractionStore]: the one save and load rule every reader provider
 * uses. A 0 saved on an early exit would put a mid-page position back to the
 * top of the page, so 0 is never written.
 */
class ScrollFractionStoreTest {

    private val writes = mutableListOf<Triple<String, Long, Float>>()

    private fun store(scope: TestScope, read: suspend (String, Long) -> Float? = { _, _ -> null }) =
        ScrollFractionStore(
            diagName = "test",
            read = read,
            write = { id, profileId, fraction -> writes += Triple(id, profileId, fraction) },
            scope = { scope },
        )

    @Test
    fun `a fraction is saved on the session's row`() = runTest {
        store(this).save("TANK_1", 7L, 0.4f)
        advanceUntilIdle()
        assertEquals(listOf(Triple("TANK_1", 7L, 0.4f)), writes)
    }

    @Test
    fun `0 is never saved over a stored position`() = runTest {
        store(this).save("arc", 7L, 0f)
        store(this).save("arc", 7L, -0.2f)
        advanceUntilIdle()
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `a fraction past the page is saved as its end`() = runTest {
        store(this).save("arc", 7L, 1.5f)
        advanceUntilIdle()
        assertEquals(listOf(Triple("arc", 7L, 1f)), writes)
    }

    @Test
    fun `a failed write is dropped without failing the session`() = runTest {
        ScrollFractionStore("test", write = { _, _, _ -> throw IOException("db") }, scope = { this }).save("arc", 7L, 0.4f)
        advanceUntilIdle()
    }

    @Test
    fun `load gives the stored fraction, clamped`() = runTest {
        assertEquals(0.3f, store(this) { _, _ -> 0.3f }.load("arc", 7L))
        assertEquals(1f, store(this) { _, _ -> 2f }.load("arc", 7L))
    }

    @Test
    fun `nothing stored or an unreadable row loads as the top`() = runTest {
        assertEquals(0f, store(this) { _, _ -> null }.load("arc", 7L))
        assertEquals(0f, store(this) { _, _ -> throw IOException("db") }.load("arc", 7L))
    }

    @Test
    fun `a cancelled load stays cancelled`() = runTest {
        try {
            store(this) { _, _ -> throw CancellationException("closed") }.load("arc", 7L)
            fail("cancellation was swallowed")
        } catch (_: CancellationException) {
        }
    }
}
