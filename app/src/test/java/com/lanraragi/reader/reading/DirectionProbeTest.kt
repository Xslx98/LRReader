package com.lanraragi.reader.reading

import com.lanraragi.reader.client.api.HeaderResponse
import com.lanraragi.reader.dao.BookKey
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DirectionProbeTest {
    private val server = ProbeServer(1, 2)
    private val ready = ProbeAccess(true, false, false, true)
    private val source = DirectionSourceKey(BookKey(1, false, "a"), "content", 100)
    private val key = ProbeKey(source, server, 1)
    private fun tall(i: Int) = HeaderResponse(206, BodyPage(i, 100, 500), 13)
    private fun normal(i: Int) = HeaderResponse(206, BodyPage(i, 100, 150), 13)
    private fun TestScope.scheduler() = DirectionProbe(backgroundScope) { testScheduler.currentTime }

    @Test
    fun dwellAndListMustBothBeReadyAndTwoGoodPagesStopEarly() = runTest {
        val probe = scheduler()
        val calls = mutableListOf<Int>()
        val result = async {
            probe.detail(key, 0, 0, emptyList(), { ready }) {
                calls.add(it)
                tall(it)
            }
        }
        advanceTimeBy(150)
        assertTrue(calls.isEmpty())
        assertEquals(listOf(50, 25), result.await().map { it.index })
        assertEquals(listOf(50, 25), calls)
        val late = key.copy(source = source.copy(stamp = "late"))
        probe.detail(late, 0, 0, listOf(tall(50).value!!), { ready }) {
            assertEquals(150L, currentTime)
            tall(it)
        }
    }

    @Test
    fun shareWorkSkipKnownRespectCooldownAndAllowExplicitRetry() = runTest {
        val probe = scheduler()
        val calls = mutableListOf<Int>()
        suspend fun read(retry: Boolean = false) =
            probe.detail(key, 0, 0, listOf(normal(50).value!!), { ready }, retry) {
                calls.add(it)
                delay(20)
                normal(it)
            }
        val a = async { read() }
        val b = async { read() }
        advanceTimeBy(158)
        a.cancelAndJoin()
        assertEquals(3, b.await().size)
        assertTrue(read().isEmpty())
        assertEquals(3, calls.distinct().size)
        assertFalse(50 in calls)
        assertEquals(3, read(true).size)
        assertEquals(6, calls.size)
    }

    @Test
    fun atMostTwoGlobalRequestsAndLastCancellationReleasesPermit() = runTest {
        val probe = scheduler()
        var active = 0
        val started = mutableListOf<Int>()
        val jobs = List(5) { n ->
            launch {
                val book = source.copy(key = source.key.copy(book = n.toString()))
                probe.detail(key.copy(source = book), 0, 0, emptyList(), { ready }) {
                    started.add(n)
                    assertTrue(++active <= 2)
                    try { awaitCancellation() } finally { active-- }
                }
            }
        }
        advanceTimeBy(151)
        assertEquals(2, active)
        jobs[started.first()].cancelAndJoin()
        advanceTimeBy(10)
        assertEquals(3, started.size)
        jobs.forEach { it.cancelAndJoin() }
        runCurrent()
        assertEquals(0, active)
    }

    @Test
    fun changedPolicyCancelsActiveTransportAndAuthSurvivesExplicitRetry() = runTest {
        val probe = scheduler()
        var access = ready
        var cancelled = false
        val pending = async {
            probe.detail(key, 0, 0, emptyList(), { access }) {
                try { awaitCancellation() } finally { cancelled = true }
            }
        }
        advanceTimeBy(155)
        access = ready.copy(unmetered = false)
        advanceTimeBy(150)
        assertTrue(cancelled)
        assertTrue(pending.await().isEmpty())
        var count = 0
        repeat(2) {
            probe.detail(key, 0, 1, emptyList(), { access }, true) {
                count++
                HeaderResponse(403, null, 0)
            }
        }
        assertEquals(1, count)
    }

    @Test
    fun localUsesFiveOrTwelveAndCannotPublishAfterExpiry() = runTest {
        val probe = scheduler()
        val local = key.copy(server = null)
        assertEquals(5, probe.local(local, 100, emptyList(), { true }) { normal(it).value }.size)
        val changed = local.copy(source = source.copy(stamp = "new"))
        assertEquals(12, probe.local(changed, 100, emptyList(), { true }) {
            if (it == 50) tall(it).value else normal(it).value
        }.size)
        assertTrue(probe.local(local.copy(revision = 2), 25, emptyList(), { true }, true) {
            withContext(NonCancellable) { delay(500) }
            tall(it).value
        }.isEmpty())
        assertEquals(25L, currentTime)
    }

    @Test
    fun invalidLocalPagesStillConsumeBudget() = runTest {
        var reads = 0
        scheduler().local(key.copy(server = null), 100, emptyList(), { true }) {
            reads++
            null
        }
        assertEquals(5, reads)
    }

    @Test
    fun failedTransportBacksOffAcrossBooks() = runTest {
        val probe = scheduler()
        var calls = 0
        repeat(4) { n ->
            probe.detail(key.copy(source = source.copy(stamp = "book$n")), 0, 0, emptyList(), { ready }) {
                calls++
                throw java.net.SocketTimeoutException()
            }
        }
        assertEquals(3, calls)
    }

    @Test
    fun conflictDefersRebindForAWeek() = runTest {
        val probe = scheduler()
        suspend fun read() = probe.detail(key, 0, 0, emptyList(), { ready }) {
            if (it == 50) tall(it) else normal(it)
        }
        assertEquals(3, read().size)
        advanceTimeBy(604_799_999)
        assertTrue(read().isEmpty())
        advanceTimeBy(1)
        assertEquals(3, read().size)
    }

    @Test
    fun blockedProviderCannotHoldReaderOrStartAnotherReadAfterDeadline() = runBlocking {
        val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        val probe = DirectionProbe(scope) { System.nanoTime() / 1_000_000 }
        val entered = CompletableDeferred<Unit>()
        val release = java.util.concurrent.CountDownLatch(1)
        val calls = java.util.concurrent.atomic.AtomicInteger()
        try {
            val pending = async {
                probe.local(key.copy(server = null), 250, emptyList(), { true }) {
                    calls.incrementAndGet()
                    entered.complete(Unit)
                    release.await(5, java.util.concurrent.TimeUnit.SECONDS)
                    normal(it).value
                }
            }
            withTimeout(1500) {
                entered.await()
                assertTrue(pending.await().isEmpty())
                assertEquals(1L, release.count)
            }
        } finally {
            release.countDown()
            scope.coroutineContext.job.cancelAndJoin()
        }
        assertEquals(1, calls.get())
    }

    @Test
    fun noSpeculationOnTankOrForeignProfileOrKnownResult() = runTest {
        val probe = scheduler()
        val tank = key.copy(source = source.copy(key = source.key.copy(tank = true)))
        val other = key.copy(server = server.copy(profile = 2))
        for (request in listOf(tank, other, key)) {
            val known = if (request == key) listOf(tall(25).value!!, tall(50).value!!) else emptyList()
            probe.detail(request, 0, 0, known, { ready }) { throw AssertionError("Unexpected fetch") }
        }
    }

    @Test
    fun lateReadFailureRetainsUsefulSamplesAndRetryCannotShortenConflict() = runTest {
        val probe = scheduler()
        val local = key.copy(server = null)
        val pages = probe.local(local, 100, emptyList(), { true }) {
            when (it) {
                50 -> tall(it).value
                25 -> normal(it).value
                else -> throw java.io.EOFException()
            }
        }
        assertEquals(listOf(50, 25), pages.map { it.index })
        probe.local(local, 100, emptyList(), { true }, true) { throw java.io.IOException() }
        advanceTimeBy(600_001)
        assertTrue(probe.local(local, 100, emptyList(), { true }) { tall(it).value }.isEmpty())
    }

    @Test
    fun manualRetryDoesNotInheritAnAutomaticAttemptsMissingPages() = runTest {
        val probe = scheduler()
        val first = async {
            probe.detail(key, 0, 0, listOf(normal(50).value!!), { ready }) {
                delay(20)
                normal(it)
            }
        }
        advanceTimeBy(155)
        val retry = probe.detail(key, 0, 0, emptyList(), { ready }, true, ::tall)
        assertEquals(listOf(50, 25), retry.map { it.index })
        assertEquals(3, first.await().size)
    }

    @Test
    fun firstSubscriberLeavingDoesNotRevokeTheOthersPermission() = runTest {
        val probe = scheduler()
        var visible = true
        val a = async {
            probe.detail(key, 0, 0, emptyList(), { ready.copy(foreground = visible) }) {
                delay(200)
                tall(it)
            }
        }
        val b = async { probe.detail(key, 0, 0, emptyList(), { ready }) { tall(it) } }
        advanceTimeBy(160)
        visible = false
        a.cancelAndJoin()
        assertEquals(2, b.await().size)
    }

    @Test
    fun purgingAnOwnerCancelsOnlyItsOperationsAndResetsCooldown() = runTest {
        val probe = scheduler()
        val active = async { probe.detail(key, 0, 0, emptyList(), { ready }) { awaitCancellation() } }
        advanceTimeBy(160)
        probe.purge(2)
        assertTrue(active.isActive)
        probe.purge(1)
        active.join()
        assertTrue(active.isCancelled)
        assertEquals(2, probe.detail(key, 0, 0, emptyList(), { ready }) { tall(it) }.size)
    }
}
