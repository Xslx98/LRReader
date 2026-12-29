package com.lanraragi.reader.reading

import com.lanraragi.reader.client.api.HeaderResponse
import java.io.InterruptedIOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

internal data class ProbeKey(val source: DirectionSourceKey, val server: ProbeServer?, val revision: Long) {
    // Scheduling hints must not partition cooldowns or duplicate flights.
    var pending: Set<Int> = emptySet()
}

/** Owns only optional work. The scope lives on IO, independently of the caller and of required page loads. */
internal class DirectionProbe(private val scope: CoroutineScope, private val clock: () -> Long) {
    private class Flight {
        val readers = java.util.concurrent.CopyOnWriteArrayList<() -> Boolean>()
        lateinit var work: Deferred<List<BodyPage>>
        fun allowed() = readers.any { it() }
    }

    private data class Attempt(val key: ProbeKey, val retry: Boolean, val mode: Int)
    private val flights = mutableMapOf<Attempt, Flight>()
    private val cooldown = linkedMapOf<ProbeKey, Long>()
    private val health = DirectionProbePolicy(clock)
    private val network = Semaphore(2)
    private val disk = Semaphore(2)

    private suspend fun join(
        key: ProbeKey, retry: Boolean, mode: Int, eligible: () -> Boolean,
        work: suspend (Flight) -> List<BodyPage>,
    ): List<BodyPage> {
        val attempt = Attempt(key, retry, mode)
        val flight = synchronized(flights) {
            if (!retry && attempt !in flights && clock() < (cooldown[key] ?: 0)) return emptyList()
            flights.getOrPut(attempt) {
                val previous = flights.filterKeys { it.key == key }.values.map { it.work }
                val next = Flight()
                next.work = scope.async(start = CoroutineStart.LAZY) {
                    try {
                        // An explicit retry is its own attempt, serialized behind any older request.
                        previous.forEach { it.join() }
                        work(next)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (ignored: Exception) {
                        emptyList()
                    }
                }
                next
            }.also { it.readers.add(eligible) }
        }
        return try {
            flight.work.await()
        } finally {
            val last = synchronized(flights) {
                flight.readers.remove(eligible)
                flight.readers.isEmpty() && flights.remove(attempt, flight)
            }
            if (last) flight.work.cancel()
        }
    }

    fun purge(profile: Long) {
        val stale = synchronized(flights) {
            cooldown.keys.removeAll { it.source.key.profile == profile }
            val removed = flights.filterKeys { it.key.source.key.profile == profile }
            flights.keys.removeAll(removed.keys)
            removed.values
        }
        stale.forEach { it.work.cancel() }
        health.purge(profile)
    }

    private fun throttle(key: ProbeKey, conflict: Boolean) = synchronized(flights) {
        val old = cooldown.remove(key) ?: 0L
        cooldown[key] = maxOf(old, clock() + if (conflict) 604_800_000 else 600_000)
        if (cooldown.size > 512) cooldown.remove(cooldown.keys.first())
    }

    /** Only called with an already delivered file list. The dwell starts at visibility, not list receipt. */
    suspend fun detail(
        key: ProbeKey,
        visibleSince: Long,
        mode: Int,
        known: List<BodyPage>,
        access: () -> ProbeAccess,
        retry: Boolean = false,
        fetch: suspend (Int) -> HeaderResponse<BodyPage>,
    ): List<BodyPage> {
        val server = key.server ?: return emptyList()
        if (server.profile != key.source.key.profile || key.source.key.tank) return emptyList()
        if (!retry) delay(150 - (clock() - visibleSince))
        return join(key, retry, mode, { access().permits(mode) }) { flight ->
            fun permitted() = health.allowed(server) && flight.allowed()
            withTimeoutOrNull(if (retry) 10_000L else 4_000L) {
                sample(key, known, retry) { index ->
                    network.withPermit {
                        if (!permitted()) return@withPermit null
                        throttle(key, false)
                        request(server, ::permitted) { fetch(index) }
                    }
                }
            }.orEmpty()
        }
    }

    private suspend fun request(
        server: ProbeServer,
        allowed: () -> Boolean,
        fetch: suspend () -> HeaderResponse<BodyPage>,
    ): BodyPage? = coroutineScope {
        val active = async { fetch() }
        val monitor = launch {
            while (isActive) {
                delay(100)
                if (!allowed()) active.cancel()
            }
        }
        try {
            val response = active.await()
            health.record(server, response.code)
            response.value
        } catch (ignored: CancellationException) {
            currentCoroutineContext().ensureActive()
            null
        } finally {
            monitor.cancel()
        }
    }

    /** The last subscriber cancels without joining a potentially non-interruptible provider. */
    suspend fun local(
        key: ProbeKey,
        remainingMillis: Long,
        known: List<BodyPage>,
        allowed: () -> Boolean,
        retry: Boolean = false,
        read: suspend (Int) -> BodyPage?,
    ): List<BodyPage> = withTimeoutOrNull(remainingMillis) {
        require(key.server == null)
        join(key, retry, -1, allowed) { flight ->
            disk.withPermit {
                sample(key, known, retry) { index ->
                    if (flight.allowed()) {
                        throttle(key, false)
                        read(index)
                    } else null
                }
            }
        }
    }.orEmpty()

    private suspend fun sample(
        key: ProbeKey,
        known: List<BodyPage>,
        retry: Boolean,
        read: suspend (Int) -> BodyPage?,
    ): List<BodyPage> {
        val total = key.source.total
        val local = key.server == null
        val pages = mutableListOf<BodyPage>()
        val base = if (retry) emptyList() else known
        val targets = ComicSamples.targets(total, base.mapTo(mutableSetOf()) { it.index }, if (local) 12 else 3, key.pending)
        try {
            for ((attempt, index) in targets.withIndex()) {
                currentCoroutineContext().ensureActive()
                val done = ComicGeometry.classify(total, base + pages).type != null
                if (done || (attempt >= 5 && !conflict(base + pages))) break
                val page = read(index)
                if (page != null && page.index == index) pages.add(page)
            }
        } catch (ignored: InterruptedIOException) {
            currentCoroutineContext().ensureActive()
            key.server?.let { health.record(it, 408) }
        } catch (ignored: java.io.IOException) {
            // Preserve valid observations collected before a broken page or connection.
            key.server?.let { health.record(it, 0) }
        }
        currentCoroutineContext().ensureActive()
        val all = base + pages
        if (pages.isNotEmpty() && conflict(all) && ComicGeometry.classify(total, all).type == null) throttle(key, true)
        return pages
    }

    private fun conflict(pages: List<BodyPage>) =
        pages.any { it.band >= AspectBand.STRONG } && pages.any { it.band < AspectBand.STRONG }
}
