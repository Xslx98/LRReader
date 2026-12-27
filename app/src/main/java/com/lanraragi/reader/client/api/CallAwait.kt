package com.lanraragi.reader.client.api

import java.io.IOException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Response

/** Extend call cancellation beyond headers until the blocking body read ends. */
internal suspend fun <T> Call.awaitBody(read: (Response) -> T): T = await().use { response ->
    suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { cancel() }
        // A cancelled socket can throw IOException here. Resume the continuation
        // so an already cancelled caller observes its CancellationException.
        val value = try {
            read(response)
        } catch (e: Exception) {
            continuation.resumeWithException(e)
            return@suspendCancellableCoroutine
        }
        continuation.resume(value)
    }
}

/**
 * Suspends until the call completes, propagating coroutine cancellation to
 * the underlying OkHttp call (audit finding NET-3).
 *
 * - Backed by [Call.enqueue], so the waiting coroutine does not block an IO
 *   dispatcher thread while the request is in flight.
 * - On coroutine cancellation, [Call.cancel] severs the connection and the
 *   await site throws [kotlinx.coroutines.CancellationException]; the
 *   IOException("Canceled") that OkHttp subsequently reports resumes an
 *   already-cancelled continuation and is dropped.
 * - If the response lands while cancellation races in, the onCancellation
 *   block closes it so the connection is not leaked.
 * - After resume, reading the body (`.use { … }`) is outside the cancellable
 *   window — accepted for KB-sized JSON metadata bodies. Streaming paths
 *   (reader page cache, download worker) instead hold the [Call] and cancel
 *   it from lifecycle hooks.
 */
internal suspend fun Call.await(): Response = suspendCancellableCoroutine { cont ->
    cont.invokeOnCancellation { cancel() }
    enqueue(object : Callback {
        override fun onResponse(call: Call, response: Response) {
            cont.resume(response) { _, resp, _ -> runCatching { resp.close() } }
        }

        override fun onFailure(call: Call, e: IOException) {
            cont.resumeWithException(e)
        }
    })
}
