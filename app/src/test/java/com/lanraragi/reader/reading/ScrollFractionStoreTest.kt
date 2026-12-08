package com.lanraragi.reader.reading

import com.lanraragi.reader.dao.SavedScroll
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.coroutines.EmptyCoroutineContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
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

    private data class Write(val id: String, val profileId: Long, val page: Int, val fraction: Float)

    private val writes = mutableListOf<Write>()

    private fun store(scope: TestScope, read: suspend (String, Long) -> SavedScroll? = { _, _ -> null }) =
        ScrollFractionStore(
            diagName = "test",
            read = read,
            write = { id, profileId, page, fraction -> writes += Write(id, profileId, page, fraction) },
            scope = { scope },
            writeContext = EmptyCoroutineContext,
        )

    @Test
    fun `a fraction is saved with its page on the session's row`() = runTest {
        store(this).save("TANK_1", 7L, 5, 0.4f)
        advanceUntilIdle()
        assertEquals(listOf(Write("TANK_1", 7L, 5, 0.4f)), writes)
    }

    @Test
    fun `writes land in the order they were asked for`() {
        // A page turn's save, then the exit's a moment later: the slow first
        // write must not land after the second. Like Room's, the write
        // suspends onto another executor while it runs.
        val order = mutableListOf<Int>()
        val done = CountDownLatch(2)
        val store = ScrollFractionStore(
            diagName = "test",
            write = { _, _, page, _ ->
                withContext(Dispatchers.Default) { if (page == 1) delay(SLOW_WRITE_MS) }
                synchronized(order) { order += page }
                done.countDown()
            },
            scope = { CoroutineScope(Dispatchers.IO) },
        )
        store.save("arc", 7L, 1, 0.01f)
        store.save("arc", 7L, 2, 0.5f)
        assertTrue(done.await(5, TimeUnit.SECONDS))
        assertEquals(listOf(1, 2), order)
    }

    @Test
    fun `a fraction of no page is not saved`() = runTest {
        store(this).save("arc", 7L, -1, 0.4f)
        advanceUntilIdle()
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `0 is never saved over a stored position`() = runTest {
        store(this).save("arc", 7L, 2, 0f)
        store(this).save("arc", 7L, 2, -0.2f)
        advanceUntilIdle()
        assertTrue(writes.isEmpty())
    }

    @Test
    fun `a fraction past the page is saved as its end`() = runTest {
        store(this).save("arc", 7L, 2, 1.5f)
        advanceUntilIdle()
        assertEquals(listOf(Write("arc", 7L, 2, 1f)), writes)
    }

    @Test
    fun `a failed write is dropped without failing the session`() = runTest {
        ScrollFractionStore("test", write = { _, _, _, _ -> throw IOException("db") }, scope = { this }, writeContext = EmptyCoroutineContext)
            .save("arc", 7L, 2, 0.4f)
        advanceUntilIdle()
    }

    @Test
    fun `load gives the stored position, fraction clamped`() = runTest {
        assertEquals(SavedScroll(4, 0.3f), store(this) { _, _ -> SavedScroll(4, 0.3f) }.load("arc", 7L))
        assertEquals(SavedScroll(4, 1f), store(this) { _, _ -> SavedScroll(4, 2f) }.load("arc", 7L))
    }

    @Test
    fun `nothing stored or an unreadable row loads as the top`() = runTest {
        assertEquals(ScrollFractionStore.NOTHING, store(this) { _, _ -> null }.load("arc", 7L))
        assertEquals(ScrollFractionStore.NOTHING, store(this) { _, _ -> throw IOException("db") }.load("arc", 7L))
    }

    @Test
    fun `a cancelled load stays cancelled`() = runTest {
        try {
            store(this) { _, _ -> throw CancellationException("closed") }.load("arc", 7L)
            fail("cancellation was swallowed")
        } catch (_: CancellationException) {
        }
    }

    private companion object {
        const val SLOW_WRITE_MS = 200L
    }
}
