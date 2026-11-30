package com.lanraragi.reader.reading

import android.content.Context
import android.util.Log
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.client.api.LRRTankoubonApi
import kotlinx.coroutines.CancellationException

/**
 * Pushes tank pages whose PUT failed (offline reading) once a server is
 * reachable again: at app start, on every return of connectivity, and when
 * the tank is opened. Before each push the server's current value is read
 * and [TankProgress.reconcile]d, so a page read here offline never
 * overwrites a position another device reached meanwhile.
 *
 * The single-archive sibling is [ArchiveProgressOutbox]. All state lives in
 * [TankProgress]; this object holds none.
 */
object TankProgressOutbox {

    private const val TAG = "TankProgressOutbox"

    /**
     * Push the pending page of [tankId] to [baseUrl] if it still stands.
     * A network failure keeps it; a permanent HTTP 4xx (tank gone) drops it.
     *
     * @param fetch reads the tank's 1-indexed server progress (0: none)
     * @param put sends the 1-indexed page
     */
    @Suppress("LongParameterList")
    suspend fun flushOne(
        context: Context,
        baseUrl: String,
        tankId: String,
        fetch: suspend (baseUrl: String, tankId: String) -> Int,
        put: suspend (baseUrl: String, tankId: String, page1: Int) -> Unit,
        clockMillis: () -> Long = System::currentTimeMillis,
    ) {
        if (TankProgress.pendingPage0(context, tankId) < 0) return
        try {
            val fetchedAt = clockMillis()
            TankProgress.reconcile(context, tankId, TankProgress.Server(fetch(baseUrl, tankId), fetchedAt))
            // Read after the fetch: a live session may have queued a newer page meanwhile.
            val page0 = TankProgress.pendingPage0(context, tankId)
            if (page0 < 0) return
            TankProgress.markSending(context, tankId, page0)
            put(baseUrl, tankId, page0 + 1)
            TankProgress.markSynced(context, tankId, page0, clockMillis())
        } catch (e: CancellationException) {
            throw e
        } catch (e: LRRHttpException) {
            if (e.isPermanentClientError) {
                TankProgress.dropPending(context, tankId, TankProgress.pendingPage0(context, tankId))
            } else {
                Log.e(TAG, "Tank progress push refused for now; kept for the next attempt", e)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Tank progress push failed; kept for the next attempt", e)
        }
    }

    /** [flushOne] for every pending page that knows its server. */
    suspend fun flush(
        context: Context,
        fetch: suspend (baseUrl: String, tankId: String) -> Int,
        put: suspend (baseUrl: String, tankId: String, page1: Int) -> Unit,
    ) {
        for (entry in TankProgress.pendingEntries(context)) {
            flushOne(context, entry.baseUrl, entry.tankId, fetch, put)
        }
    }

    /** [flush] against the real servers. The auth interceptor picks each host's key. */
    suspend fun flushToServers(context: Context) {
        if (TankProgress.pendingEntries(context).isEmpty()) return
        flush(context, serverFetch(), serverPut())
    }

    /** [flushOne] against the real server at [baseUrl]. */
    suspend fun flushOneToServer(context: Context, baseUrl: String, tankId: String) =
        flushOne(context, baseUrl, tankId, serverFetch(), serverPut())

    // Page 0 of the member list: the progress without every member's metadata.
    private fun serverFetch(): suspend (String, String) -> Int = { baseUrl, tankId ->
        LRRTankoubonApi.getTankoubonFull(ServiceRegistry.networkModule.okHttpClient, baseUrl, tankId, page = 0)
            .result.progress
    }

    private fun serverPut(): suspend (String, String, Int) -> Unit = { baseUrl, tankId, page1 ->
        LRRTankoubonApi.updateTankProgress(ServiceRegistry.networkModule.okHttpClient, baseUrl, tankId, page1)
    }
}
