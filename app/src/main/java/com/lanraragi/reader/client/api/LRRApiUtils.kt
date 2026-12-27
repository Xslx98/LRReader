package com.lanraragi.reader.client.api

import android.content.Context
import android.util.Log
import com.lanraragi.reader.R
import com.lanraragi.reader.client.exception.isCertificateTrustFailure
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.serializer
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import java.io.IOException
import javax.net.ssl.SSLException
import com.lanraragi.reader.util.CappedInputStream

/**
 * Shared utilities for all LRR API classes.
 * Shared across domain-specific API classes (LRRServerApi, LRRArchiveApi, etc.)
 */

private const val TAG = "LRRApi"

/**
 * Mutations with no result body share one coroutine state machine. Build the
 * request on IO too. A disabled progress endpoint returns null before dispatch.
 */
internal suspend fun OkHttpClient.sendMutation(
    io: CoroutineDispatcher = Dispatchers.IO,
    buildRequest: () -> Request?,
): Unit = withContext(io) {
    val request = buildRequest() ?: return@withContext
    newCall(request).await().use { ensureSuccess(it) }
}

/**
 * Parse [baseUrl] into an [okhttp3.HttpUrl], throwing a clear [IOException]
 * instead of crashing with NPE if the URL is malformed.
 */
internal fun parseBaseUrl(baseUrl: String): okhttp3.HttpUrl {
    return baseUrl.toHttpUrlOrNull()
        ?: throw IOException("Invalid server URL: $baseUrl")
}

/**
 * Resolve a per-page link returned by the server against the configured
 * [serverUrl]. LANraragi's documented page paths come in two shapes —
 * absolute (`/api/archives/<id>/page?path=...`) and document-relative
 * (`./api/...`, which the project's own test fixtures use). Both mean
 * "relative to the server's mount root": the server does not know the
 * external prefix when it is deployed behind a reverse proxy at a
 * sub-path (e.g. `http://host/lanraragi`). A plain [okhttp3.HttpUrl.resolve]
 * would therefore be wrong for both shapes — a root-absolute reference
 * replaces the entire base path and `./` against a no-trailing-slash base
 * drops its last segment, either way producing `http://host/api/...` and
 * 404ing every page while the `addPathSegments`-built endpoints keep
 * working. Instead, strip the `./`/`/` prefix and resolve against the
 * base treated as a directory, which preserves the sub-path. Resolution
 * keeps the link's existing encoding (no re-encoding).
 *
 * The page URL comes from the server, so it must stay on that server
 * (audit C48 / SEC-08): an absolute URL is accepted only with the server's
 * scheme, host and port, and no form may leave the base path (`../`
 * escapes). Anything else is refused with [IOException] instead of being
 * fetched — possibly with another profile's key.
 */
internal fun resolvePageUrl(serverUrl: String, pagePath: String): String {
    val base = parseBaseUrl(serverUrl)
    val baseDir = if (base.encodedPath.endsWith("/")) {
        base
    } else {
        base.newBuilder().encodedPath(base.encodedPath + "/").build()
    }
    val absolute = pagePath.toHttpUrlOrNull()
    val resolved = absolute
        ?: baseDir.resolve(pagePath.removePrefix("./").removePrefix("/"))
        ?: throw IOException("Cannot resolve page path '$pagePath' against $serverUrl")
    if (!isOnServer(resolved, baseDir)) {
        throw IOException("Page URL outside the server refused: $pagePath")
    }
    return resolved.toString()
}

/** Same scheme, host and port as [baseDir], and a path under it. */
private fun isOnServer(url: okhttp3.HttpUrl, baseDir: okhttp3.HttpUrl): Boolean =
    url.scheme == baseDir.scheme && url.host == baseDir.host && url.port == baseDir.port &&
        url.encodedPath.startsWith(baseDir.encodedPath)

/**
 * Lowercase hex rendering shared by the SHA-1 fingerprint helpers
 * ([LRRArchiveApi.computeArchiveId], [LRRArchiveApi.computeFileChecksum],
 * the synthetic import arcid) — LANraragi ids/checksums are 40 lowercase
 * hex chars.
 */
internal fun ByteArray.toHexLower(): String =
    joinToString("") { "%02x".format(it.toInt() and 0xFF) }

/**
 * Shared Json instance with lenient parsing: unknown keys are skipped, and a null
 * or unknown enum value for a property with a default takes the default instead of
 * failing the whole response (audit C47).
 */
internal val lrrJson = Json {
    ignoreUnknownKeys = true
    coerceInputValues = true
}

/** Shared JSON media type constant. */
internal val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaTypeOrNull()

/** Empty request body for POST/PUT calls that don't send data. */
internal val EMPTY_REQUEST_BODY: RequestBody = ByteArray(0).toRequestBody()

/**
 * Thrown when the server returns a non-2xx HTTP status code. [serverError]
 * carries the `error` message from the response body when LANraragi sent a JSON
 * `{success:0, error:"…"}` envelope (e.g. 409 duplicate, 417 checksum, 423
 * locked, 400 "Server-side Progress Tracking is disabled"), so callers can
 * surface the server's reason instead of a bare status code. Null when the body
 * was absent or not a JSON error envelope (e.g. an HTML reverse-proxy page).
 * [retryAfterMillis] is the response's `Retry-After` (delta-seconds form only),
 * so a retrying caller can honour a 429/503 back-off request.
 */
class LRRHttpException(
    val code: Int,
    val serverError: String? = null,
    val retryAfterMillis: Long? = null,
) : IOException(serverError ?: "HTTP $code") {

    /**
     * True for a 4xx that will fail again however often it is retried (400
     * progress tracking disabled, 404/410 archive gone). 401/403 (no key yet,
     * e.g. after a credential reset or a restore), 408, 423 and 429 are not:
     * a durable outbox must keep its entry for a later attempt (audit
     * 2026-10-06c REL-02).
     */
    val isPermanentClientError: Boolean
        get() = code in 400..499 && code !in RETRYABLE_CLIENT_CODES

    private companion object {
        val RETRYABLE_CLIENT_CODES = setOf(401, 403, 408, 423, 429)
    }
}

/** Thrown when the server returns a 2xx response but an empty body. */
class LRREmptyBodyException : IOException()

internal class InvalidPreviewException(message: String) : IOException(message)

/** Include chunked and transparently inflated bodies in the actual byte budget. */
internal fun ResponseBody.bounded(limit: Long): ResponseBody {
    if (contentLength() > limit || source().request(limit + 1)) throw LRRBodyTooLargeException(limit)
    return this
}

internal fun Response.previewBytes(limit: Long): ByteArray {
    val content = body ?: throw LRREmptyBodyException()
    if (content.contentType()?.subtype == "html") throw InvalidPreviewException("HTML instead of an image")
    return content.bounded(limit).bytes()
}

/** Thrown when a required field is missing from the server's JSON response. */
class LRRMissingFieldException(field: String) : IOException("Missing field: $field")

/**
 * Thrown when a 2xx response is not JSON (e.g. a reverse proxy's HTML login
 * page). A malformed answer, not a transport error: retrying will not help.
 */
class LRRUnexpectedContentTypeException(contentType: String) :
    IOException("Expected JSON response but got $contentType")

/** `Retry-After` in milliseconds; only the delta-seconds form is understood. */
internal fun parseRetryAfterMillis(header: String?): Long? =
    header?.trim()?.toLongOrNull()?.takeIf { it >= 0 }?.let { it * 1000 }

/**
 * Upper bound for a JSON body decoded by [decodeJsonBody]. The largest
 * response the app reads is `/api/database/stats`: ~10-20 MB of JSON for a
 * 100k-archive library with per-archive unique tags (audit C41).
 */
internal const val MAX_JSON_BODY_BYTES: Long = 32L * 1024 * 1024

/** How much of a non-2xx body [ensureSuccess] reads to find LANraragi's `{error}` envelope. */
internal const val MAX_ERROR_BODY_BYTES: Long = 64L * 1024

/** Thrown when a JSON body is larger than the decode cap; permanent, never retried. */
class LRRBodyTooLargeException(val limit: Long) : IOException("Response body exceeds $limit bytes")

/**
 * Decode the response body as JSON straight from the byte stream, so a large
 * list never exists as one UTF-16 String next to its object graph. The body
 * is cut off at [maxBytes] (declared Content-Length or bytes actually read).
 */
internal inline fun <reified T> decodeJsonBody(response: Response, maxBytes: Long = MAX_JSON_BODY_BYTES): T =
    decodeJsonBody(response, serializer<T>(), maxBytes)

@OptIn(ExperimentalSerializationApi::class)
internal fun <T> decodeJsonBody(response: Response, deserializer: DeserializationStrategy<T>, maxBytes: Long): T {
    val body = response.body ?: throw LRREmptyBodyException()
    if (body.contentLength() > maxBytes) throw LRRBodyTooLargeException(maxBytes)
    return CappedInputStream(body.byteStream(), maxBytes, ::LRRBodyTooLargeException).use { lrrJson.decodeFromStream(deserializer, it) }
}


/**
 * Thrown by [LRRAuthInterceptor] when the configured server URL is malformed
 * (contains userInfo/fragment) or when a request would downgrade the scheme
 * (HTTP for an HTTPS-configured server or vice versa). In either case the
 * request is aborted before the API key leaves the device.
 */
class LRRPlaintextRefusedException(message: String) : IOException(message)

/**
 * Thrown by client-side validators when an API method is called with an
 * argument that the OpenAPI spec would reject (wrong length, wrong format).
 * Catching this client-side prevents the malformed request from leaving the
 * device — strictly cheaper and more debuggable than waiting for the server
 * to 422 it.
 */
class LRRClientValidationException(message: String) : IllegalArgumentException(message)

/**
 * Validate that [arcid] is a 40-character lowercase SHA-1 hex string,
 * matching the `id` path parameter constraint on every `archives/{id}/...`
 * endpoint in the OpenAPI spec (`minLength: 40, maxLength: 40`).
 *
 * Returns the input unchanged so call sites can chain inline:
 * `addPathSegment(requireValidArcid(arcid))`.
 */
internal fun requireValidArcid(arcid: String): String {
    if (arcid.length != 40 || !arcid.all { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }) {
        throw LRRClientValidationException(
            "Invalid archive id (expected 40-char SHA-1 hex): '$arcid' (len=${arcid.length})"
        )
    }
    return arcid
}

/**
 * Cover thumbnail URL for an archive (`/api/archives/{id}/thumbnail`).
 * Shared by [com.lanraragi.reader.client.api.data.LRRArchive.getThumbnailUrl]
 * and the tank-cover fallback path, which only holds a bare arcid.
 */
internal fun archiveThumbnailUrl(baseUrl: String, arcid: String): String =
    parseBaseUrl(baseUrl).newBuilder()
        .addPathSegments("api/archives")
        .addPathSegment(requireValidArcid(arcid))
        .addPathSegment("thumbnail")
        .build()
        .toString()

/** Prefix of LANraragi Tankoubon IDs (e.g. "TANK_1688616437"). */
internal const val TANKOUBON_ID_PREFIX = "TANK_"

/**
 * True if [id] is a Tankoubon ID (15-char `TANK_##########`) rather than a
 * 40-char archive SHA-1. Search with `groupby_tanks` enabled mixes these into
 * the results; the archive pipeline (toArchive → getThumbnailUrl →
 * requireValidArcid) can't render them, so browse/search paths filter them out
 * defensively (the request also sends `groupby_tanks=false`).
 */
internal fun isTankoubonId(id: String): Boolean = id.startsWith(TANKOUBON_ID_PREFIX)

/** Validates a Tankoubon id ("TANK_" + epoch digits) before it is put on a URL path. */
internal fun requireValidTankId(id: String): String {
    if (!isTankoubonId(id) || id.length != 15 || !id.drop(TANKOUBON_ID_PREFIX.length).all { it in '0'..'9' }) {
        throw LRRClientValidationException(
            "Invalid tankoubon id (expected TANK_ + 10 digits): '$id' (len=${id.length})"
        )
    }
    return id
}

/**
 * Validates the member id of a STATIC category route: a 40-char archive
 * id or a `TANK_` id. Upstream `add_to_category` only checks that the key
 * exists, so tanks can be category members (spec 2026-09-22 §1/§4.3).
 */
internal fun requireValidCategoryMemberId(id: String): String =
    if (isTankoubonId(id)) requireValidTankId(id) else requireValidArcid(id)

/**
 * Validate that [categoryId] is exactly 14 characters long, matching the
 * spec's `id` constraint on category endpoints (`minLength: 14, maxLength: 14`).
 * LANraragi category IDs are formatted `SET_xxxxxxxxxx`.
 *
 * Returns the input unchanged so call sites can chain inline.
 */
internal fun requireValidCategoryId(categoryId: String): String {
    if (categoryId.length != 14) {
        throw LRRClientValidationException(
            "Invalid category id (expected 14 chars): '$categoryId' (len=${categoryId.length})"
        )
    }
    return categoryId
}

/**
 * Ensure the HTTP response is successful (2xx) and carries a JSON body.
 * Throws [LRRHttpException] on non-2xx status, or [IOException] if
 * the server returned a non-JSON content type (e.g., an HTML error page
 * from a reverse proxy).
 */
internal fun ensureSuccess(response: Response) {
    if (!response.isSuccessful) {
        // Surface the server's JSON error message when present. LANraragi sends a
        // `{success:0, error:"…"}` body on documented non-2xx responses (409
        // duplicate, 417 checksum, 423 locked, 400 "tracking disabled", …) that a
        // bare status code throws away. Reading the body here is safe: the caller
        // never reads it on the error path because this throws. Only the head is
        // read: a reverse proxy's error page can be arbitrarily large, and the
        // envelope is a few hundred bytes. peekBody does not consume or close the
        // body: callers must still close the response (they all use `.use {}`).
        val serverError = runCatching {
            response.peekBody(MAX_ERROR_BODY_BYTES).string().let(::parseLrrError)
        }.getOrNull()
        throw LRRHttpException(
            response.code, serverError, parseRetryAfterMillis(response.header("Retry-After"))
        )
    }
    val contentType = response.body?.contentType()
    if (contentType != null && !contentType.subtype.contains("json")) {
        throw LRRUnexpectedContentTypeException(contentType.toString())
    }
}

/**
 * Extract the `error` message from a LANraragi JSON error envelope, or null if
 * [body] isn't JSON or has no non-blank `error` field (e.g. a plain-text/HTML
 * error page from a reverse proxy).
 */
private fun parseLrrError(body: String): String? = runCatching {
    lrrJson.parseToJsonElement(body).jsonObject["error"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
}.getOrNull()

/**
 * Map common network exceptions to a localized user-friendly message.
 * Requires a [Context] to look up the appropriate string resource for the device locale.
 */
/** Thrown by [retryOnFailure] when the device has no network connection. */
class LRROfflineException : IOException("No network connection")

@JvmName("friendlyError")
fun friendlyError(context: Context, e: Exception): String {
    return when {
        e is LRROfflineException                 -> context.getString(R.string.lrr_offline_error)
        e is LRRCleartextRefusedException        -> context.getString(R.string.lrr_cleartext_refused_error)
        // Prefer the server's own error message when LANraragi provided one
        // (e.g. duplicate archive, locked resource, progress tracking disabled).
        e is LRRHttpException && !e.serverError.isNullOrBlank() -> e.serverError
        e is LRRHttpException -> when (e.code) {
            401, 403 -> context.getString(R.string.lrr_auth_failed_check_key)
            404      -> context.getString(R.string.lrr_not_found_404)
            in 500..503 -> context.getString(R.string.lrr_server_error_code, e.code)
            else     -> context.getString(R.string.lrr_request_failed_code, e.code)
        }
        e is LRREmptyBodyException           -> context.getString(R.string.lrr_empty_response)
        e is LRRMissingFieldException        -> context.getString(R.string.lrr_malformed_response)
        e is LRRPlaintextRefusedException    -> context.getString(R.string.lrr_plaintext_refused)
        e is java.net.SocketTimeoutException -> context.getString(R.string.lrr_timeout_error)
        // OkHttp's callTimeout aborts with a bare InterruptedIOException("timeout"),
        // not a SocketTimeoutException — map it to the same friendly message.
        // (Must follow the SocketTimeoutException branch, which is a subclass.)
        e is java.io.InterruptedIOException  -> context.getString(R.string.lrr_timeout_error)
        e is java.net.ConnectException       -> context.getString(R.string.lrr_connect_error_check)
        e is java.net.UnknownHostException   -> context.getString(R.string.lrr_dns_error)
        // A certificate nothing trusts (or one that changed since it was
        // trusted): point at the edit dialog, whose test offers to trust it.
        isCertificateTrustFailure(e)         -> context.getString(R.string.lrr_cert_untrusted_error)
        e is javax.net.ssl.SSLException      -> context.getString(R.string.lrr_ssl_error)
        else -> e.message ?: e.javaClass.simpleName
    }
}

/**
 * Retry a suspending block on transient failures (IOException, 5xx).
 * Uses exponential backoff: 500ms -> 1000ms.
 *
 * @param maxRetries maximum number of retry attempts (default: 2)
 * @param retryTimeouts false fails fast on a timeout ([java.io.InterruptedIOException],
 *   incl. [java.net.SocketTimeoutException]): for an expensive query a retry
 *   re-runs the same work on a server that is already slow (audit C35)
 * @param block the suspend function to execute with retry
 */
internal suspend fun <T> retryOnFailure(
    maxRetries: Int = 2,
    retryTimeouts: Boolean = true,
    block: suspend () -> T
): T {
    ensureNotKnownOffline()
    var lastException: Exception? = null
    repeat(maxRetries + 1) { attempt ->
        try {
            return block()
        } catch (e: IOException) {
            // A cancelled call surfaces as IOException("Canceled"). Never spend a
            // retry on a dead coroutine — and on the final attempt (no backoff
            // delay() left to convert it) never report the cancellation as a
            // network failure.
            currentCoroutineContext().ensureActive()
            // Permanent failures (4xx, cleartext/plaintext policy refusals, TLS errors)
            // cannot be fixed by retrying — fail fast instead of burning the backoff.
            if (isPermanentFailure(e) || (!retryTimeouts && isTimeout(e))) throw e
            lastException = e
            if (attempt < maxRetries) {
                val delayMs = 500L * (1 shl attempt) // 500, 1000
                Log.w(TAG, "Retry ${attempt + 1}/$maxRetries after ${delayMs}ms: ${e.message}")
                delay(delayMs)
            }
        }
    }
    throw lastException ?: IOException("Retry exhausted after ${maxRetries + 1} attempts")
}

/** Fast-fail when the device is known to be offline: avoids waiting for the connect timeout. */
private fun ensureNotKnownOffline() {
    if (OfflineProbe.isKnownOffline()) throw LRROfflineException()
}

/** Read/call timeouts ([java.net.SocketTimeoutException] is a subclass). */
private fun isTimeout(e: IOException): Boolean = e is java.io.InterruptedIOException

/** IOExceptions that are deterministic policy/protocol failures — retrying is pointless. */
private fun isPermanentFailure(e: IOException): Boolean = when {
    e is LRRHttpException && e.code in 400..499 -> true
    e is LRRCleartextRefusedException -> true
    e is LRRPlaintextRefusedException -> true
    e is LRRBodyTooLargeException -> true
    e is SSLException -> true
    else -> false
}
