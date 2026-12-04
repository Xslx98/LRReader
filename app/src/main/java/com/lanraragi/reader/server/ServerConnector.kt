package com.lanraragi.reader.server

import android.util.Log
import com.lanraragi.reader.client.api.LRRCleartextRefusedException
import com.lanraragi.reader.client.api.LRRServerApi
import com.lanraragi.reader.client.api.LRRUrlHelper
import com.lanraragi.reader.client.api.data.LRRServerInfo
import kotlinx.coroutines.CancellationException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/**
 * Connects to a candidate server for onboarding, add and edit: HTTPS first,
 * then the HTTP fallback where the cleartext policy allows it. Policy, so it
 * lives in `server`; the pure URL predicates it uses stay in
 * [LRRUrlHelper].
 */
object ServerConnector {

    private const val TAG = "ServerConnector"

    /**
     * Outcome of [connectWithFallback]. Returned (not delivered through a
     * callback) so each caller handles it inline in the coroutine it already
     * owns, keeping natural suspend sequencing and cancellation.
     */
    sealed interface ConnectResult {
        /** Connection succeeded on [resolvedUrl]. */
        data class Success(
            val resolvedUrl: String,
            val info: ServerIdentity,
            val usedHttpFallback: Boolean,
        ) : ConnectResult

        /** All attempts failed (network error or a cleartext refusal). */
        data class Failure(val error: Exception) : ConnectResult

        /**
         * An HTTPS server answered with a certificate nothing trusts yet (or
         * one that differs from the certificate trusted for it before). The
         * caller shows it; once the user trusts it ([ServerTrust.trust]) the
         * same attempt succeeds. Never followed by the HTTP fallback: a TLS
         * server is listening there, so plain HTTP cannot be the answer.
         */
        data class UntrustedCertificate(val certificate: ServerCertificate) : ConnectResult
    }

    /**
     * Build a short-timeout client suitable for connection testing.
     *
     * NET-7: strips [LRRAuthInterceptor] and [LRRCleartextRejectionInterceptor]
     * — both consult process-global / profile state that a *candidate* server
     * must not depend on. Auth rides the probe request itself
     * ([LRRServerApi.getServerInfo]'s apiKey variant); cleartext policy for
     * candidates is [connectWithFallback]'s isLanAddress gate (WAN HTTP is
     * refused before any request is issued).
     */
    @JvmStatic
    fun buildTestClient(baseClient: OkHttpClient): OkHttpClient {
        return baseClient.newBuilder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            // Imported CAs may vouch for the candidate: this client only
            // ever talks to the server being tested (audit C27 phase 2).
            .sslSocketFactory(
                ServerTrust.candidateClientTrust.socketFactory,
                ServerTrust.candidateClientTrust.trustManager,
            )
            .hostnameVerifier(ServerTrust.hostnameVerifier)
            .apply {
                networkInterceptors().removeAll {
                    it is LRRAuthInterceptor || it is LRRCleartextRejectionInterceptor
                }
            }
            .build()
    }

    /**
     * Attempt to connect to a server. If the user did not specify a protocol,
     * try HTTPS first, then fall back to HTTP (LAN or opted-in hosts only,
     * ruling R11). An explicit scheme is used as given: a failed `https://`
     * is reported as is and never retried over HTTP, which would send the
     * API key in cleartext against the user's choice (audit SEC-01).
     *
     * @param testClient   OkHttpClient with short timeouts
     * @param rawInput     user input, already normalised (no trailing slash)
     * @param apiKey       candidate server's API key, attached per-request
     *   (null/empty for open servers)
     * @param allowCleartext whether the caller has opted into plain HTTP for
     *   this server (the add/edit/onboarding cleartext toggle, or an existing
     *   profile's flag). When true, cleartext HTTP to a non-LAN host is
     *   permitted. Defaults to false (secure default) so a caller with no
     *   opt-in still refuses WAN cleartext with a key.
     *
     * Note this gate is deliberately NOT identical to the production
     * [LRRCleartextRejectionInterceptor]: this gate exempts LAN unconditionally
     * (a LAN probe is admitted regardless of [allowCleartext]) so LAN retest
     * always works, whereas the interceptor has no LAN concept and refuses any
     * saved profile whose `allowCleartext == false`. Callers persist the
     * profile's flag from the resolved scheme so an HTTP resolution is stored
     * cleartext-allowed and stays usable.
     */
    suspend fun connectWithFallback(
        testClient: OkHttpClient,
        rawInput: String,
        apiKey: String?,
        allowCleartext: Boolean = false
    ): ConnectResult = try {
        connect(testClient, rawInput, apiKey, allowCleartext)
    } catch (e: LRRSecureStorageUnavailableException) {
        Log.e(TAG, "Secure storage unavailable during connect", e)
        ConnectResult.Failure(e)
    }

    @Suppress("ReturnCount")
    private suspend fun connect(
        testClient: OkHttpClient,
        rawInput: String,
        apiKey: String?,
        allowCleartext: Boolean,
    ): ConnectResult {
        if (LRRUrlHelper.hasExplicitScheme(rawInput)) {
            // Explicit http:// to a non-LAN host would transmit the Bearer
            // key in cleartext over the WAN. Refuse before any request is
            // issued — unless the user has opted into plain HTTP for this
            // server. Same policy the fallback paths below enforce.
            if (LRRUrlHelper.isInsecureWanUrl(rawInput) && !allowCleartext) {
                return cleartextRefused(
                    "Cleartext HTTP to a non-LAN host refused: the API " +
                        "key would be sent unencrypted."
                )
            }
            try {
                val info = probe(testClient, rawInput, apiKey)
                return ConnectResult.Success(rawInput, info.toServerIdentity(), usedHttpFallback = false)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                Log.d(TAG, "Explicit URL failed: ${e.message}")
                untrustedCertificate(e, rawInput)?.let { return it }
                // No fallback for an explicit scheme: retrying an https://
                // URL over http:// would downgrade the key to cleartext.
                return ConnectResult.Failure(e)
            }
        }

        // No explicit scheme -> try HTTPS first
        val httpsUrl = "https://$rawInput"
        val httpUrl = "http://$rawInput"

        try {
            Log.d(TAG, "Trying HTTPS: $httpsUrl")
            val info = probe(testClient, httpsUrl, apiKey)
            return ConnectResult.Success(httpsUrl, info.toServerIdentity(), usedHttpFallback = false)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e1: Exception) {
            Log.d(TAG, "HTTPS failed: ${e1.message}")
            untrustedCertificate(e1, httpsUrl)?.let { return it }
        }

        // Fallback to HTTP -- only for private / LAN addresses, or when the
        // user has opted into plain HTTP for this server.
        if (LRRUrlHelper.isInsecureWanUrl(httpUrl) && !allowCleartext) {
            return cleartextRefused(
                "HTTPS failed and cleartext HTTP to a non-LAN host is refused: " +
                    "the API key would be sent unencrypted."
            )
        }
        return httpFallback(testClient, httpUrl, apiKey)
    }

    /**
     * GET /api/info on a candidate and record what it reports (progress
     * tracking, excluded namespaces), so later calls honor the spec's "check
     * /api/info first" guidance.
     */
    private suspend fun probe(testClient: OkHttpClient, baseUrl: String, apiKey: String?): LRRServerInfo =
        LRRServerApi.getServerInfo(testClient, baseUrl, apiKey)
            .also { ServerCapabilityCache.recordServerInfo(baseUrl, it) }

    /**
     * Localizable cleartext refusal: friendlyError maps
     * [LRRCleartextRefusedException] to lrr_cleartext_refused_error, whose
     * advice ("enable plain HTTP for this server, or use HTTPS") is the real
     * escape hatch. A raw SecurityException would surface the English message
     * verbatim in every locale.
     */
    private fun cleartextRefused(message: String): ConnectResult =
        ConnectResult.Failure(LRRCleartextRefusedException(message))

    /** [error] as an untrusted-certificate result for [url], or null for any other failure. */
    private fun untrustedCertificate(error: Exception, url: String): ConnectResult.UntrustedCertificate? {
        val parsed = url.toHttpUrlOrNull() ?: return null
        return untrustedCertificateIn(error, parsed.host, parsed.port)?.let { ConnectResult.UntrustedCertificate(it) }
    }

    /** Probe [httpUrl] as the plain-HTTP fallback and wrap the outcome. */
    private suspend fun httpFallback(
        testClient: OkHttpClient,
        httpUrl: String,
        apiKey: String?,
    ): ConnectResult {
        return try {
            Log.d(TAG, "Trying HTTP fallback: $httpUrl")
            val info = probe(testClient, httpUrl, apiKey)
            ConnectResult.Success(httpUrl, info.toServerIdentity(), usedHttpFallback = true)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Log.d(TAG, "HTTP fallback also failed: ${e.message}")
            ConnectResult.Failure(e)
        }
    }
}
