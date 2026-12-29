package com.lanraragi.reader.client.api

import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Authenticator
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

internal class HeaderResponse<T>(val code: Int, val value: T?, val consumed: Int)

/** Derived once per source client. Retain the profile auth, trust and cleartext checks. */
internal object LRRPageHeaderApi {
    const val LIMIT = 32 * 1024
    private val range = Regex("bytes 0-([0-9]{1,5})/([0-9]{1,19})")

    class Transport(client: OkHttpClient) {
        val http = client.newBuilder().cache(null)
            .retryOnConnectionFailure(false).followRedirects(false).followSslRedirects(false)
            .authenticator(Authenticator.NONE).callTimeout(3, TimeUnit.SECONDS)
            .addNetworkInterceptor { chain ->
                val response = chain.proceed(chain.request())
                // OkHttp can replay 503 Retry-After: 0 even with connection retries disabled.
                if (response.code == 503) response.newBuilder().removeHeader("Retry-After").build() else response
            }.build()
    }

    private fun request(base: String, id: String, path: String): Request {
        val mount = parseBaseUrl(base)
        val url = parseBaseUrl(resolvePageUrl(base, path))
        val expected = mount.newBuilder().addPathSegments("api/archives")
            .addPathSegment(requireValidArcid(id)).addPathSegment("page").build()
        val file = url.queryParameter("path")
        val badPath = file.isNullOrBlank() || file.split('/', '\\').any { it == ".." || it == "." }
        val credentials = url.username.isNotEmpty() || url.password.isNotEmpty() || url.fragment != null
        val listedPage = url.encodedPath == expected.encodedPath && url.querySize == 1
        if (credentials || !listedPage || badPath) {
            throw IOException("Invalid page probe target")
        }
        return Request.Builder().url(url).header("Range", "bytes=0-${LIMIT - 1}")
            .header("Accept-Encoding", "identity").header("Cache-Control", "no-store").build()
    }

    suspend fun <T> read(
        client: Transport, base: String, id: String, path: String, io: CoroutineDispatcher = Dispatchers.IO,
        consume: (InputStream) -> T?,
    ): HeaderResponse<T> =
        withContext(io) {
            val call = client.http.newCall(request(base, id, path))
            call.awaitBody { response ->
                val length = response.allowedLength()
                val body = response.body
                val prefix = if (length > 0 && body != null) Prefix(body.byteStream(), length) else null
                try {
                    HeaderResponse(response.code, prefix?.let(consume), prefix?.count ?: 0)
                } finally {
                    // Do not let close() drain a full image when Range was ignored.
                    val remaining = (body?.contentLength() ?: -1) - (prefix?.count ?: 0)
                    // Allow OkHttp's bounded close to reuse a connection for a small valid tail.
                    val reusable = response.code == 206 && length > 0 && remaining in 1L..4096L
                    if (remaining != 0L && !reusable) call.cancel()
                }
            }
        }

    private fun Response.allowedLength(): Int {
        if (headers("Content-Encoding").any { !it.equals("identity", true) }) return 0
        if (headers("Content-Type").any { it.startsWith("multipart/", true) || ',' in it }) return 0
        if (code == 200 && header("Content-Range") == null) return LIMIT
        if (code != 206) return 0
        val match = range.matchEntire(headers("Content-Range").singleOrNull().orEmpty())
        val end = match?.groupValues?.get(1)?.toIntOrNull() ?: -1
        val total = match?.groupValues?.get(2)?.toLongOrNull() ?: 0L
        val declared = body?.contentLength() ?: 0
        val valid = end in 0 until LIMIT && total > end && (declared == -1L || declared == end + 1L)
        return if (valid) end + 1 else 0
    }

    private class Prefix(val stream: InputStream, val limit: Int) : InputStream() {
        var count = 0
        override fun read(): Int = if (count == limit) -1 else stream.read().also { if (it >= 0) count++ }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (length == 0) return 0
            if (count == limit) return -1
            return stream.read(buffer, offset, minOf(length, limit - count)).also { if (it > 0) count += it }
        }
    }
}
