package com.lanraragi.reader.server

import android.util.Log
import com.lanraragi.reader.BuildConfig
import com.lanraragi.reader.client.api.LRRServerApi
import kotlinx.coroutines.CancellationException

private const val TAG = "ServerProgressTracking"

/**
 * Whether [conn]'s server tracks reading progress (`server_tracks_progress`):
 * the cached `/api/info` answer, or one best-effort fetch when this process
 * has not seen one (it also fills [ServerCapabilityCache], which gates the
 * progress PUTs). A server that does not track progress skips those PUTs, so
 * the progress it reports is whatever it held when tracking was turned off.
 * Any failure (offline, old server) yields true: the reported value is used,
 * as before this check existed.
 */
suspend fun tracksProgress(conn: ServerConnection): Boolean {
    val baseUrl = conn.baseUrl
    if (baseUrl.isEmpty()) return true
    ServerCapabilityCache.tracksProgress(baseUrl)?.let { return it }
    return try {
        ServerCapabilityCache.recordServerInfo(baseUrl, LRRServerApi.getServerInfo(conn.client, baseUrl))
        ServerCapabilityCache.tracksProgress(baseUrl) ?: true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // Guarded so R8 drops the whole call (docs/log-strip-cleanup.md).
        if (BuildConfig.DEBUG) Log.w(TAG, "server_tracks_progress unavailable, trusting the server: ${e.message}")
        true
    }
}
