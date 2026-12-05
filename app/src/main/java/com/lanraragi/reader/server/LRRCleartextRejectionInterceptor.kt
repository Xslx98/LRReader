package com.lanraragi.reader.server

import com.lanraragi.reader.client.api.LRRCleartextRefusedException
import com.lanraragi.reader.client.api.LRRUrlHelper
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Authoritative cleartext gate for LANraragi Reader.
 *
 * Android cannot enforce per-host cleartext whitelist for arbitrary LAN IPs at the
 * OS level (`<domain-config>` accepts hostnames but not CIDR/wildcard IPs, and
 * once `cleartextTrafficPermitted="false"` is declared, OkHttp refuses cleartext
 * BEFORE any application interceptor runs). So `network_security_config.xml`
 * keeps cleartext globally allowed and this interceptor enforces the real policy:
 *
 *   - HTTPS                                                              → allow
 *   - HTTP, host:port matches a configured profile, scheme matches,
 *     and that profile's allowCleartext == true (the user's explicit
 *     consent) or the host is a LAN address ([LRRUrlHelper.isLanAddress],
 *     the same rule the connect gate applies)                            → allow
 *   - HTTP, host:port matches a configured profile, scheme matches,
 *     no consent and not a LAN address                                   → reject
 *   - HTTP, host:port matches a configured profile, scheme differs       → reject
 *   - HTTP, no profile matches host:port                                 → reject
 *
 * A request issued before the Room flow's first emission waits for it
 * ([ProfileLookupCache.awaitLoadedBlocking]).
 *
 * Reject = throw [LRRCleartextRefusedException], a subclass of [java.io.IOException]
 * so OkHttp surfaces it as a normal network failure handled by existing
 * `try/catch (IOException)` paths.
 *
 * Comparison is done as **pure string match** on host (lowercased) and on the
 * effective port (URL's `port` field, which OkHttp normalises to the scheme
 * default automatically). No `InetAddress.getByName` — that would add IO and
 * a DNS-based bypass surface (DNS rebinding).
 */
class LRRCleartextRejectionInterceptor(
    /** The profile lookup; may throw or be null while the app is still booting. */
    private val profileLookupCache: () -> ProfileLookupCache?,
) : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url: HttpUrl = request.url

        // 1. HTTPS always passes — TLS validation is OkHttp's job, not ours.
        if (url.scheme.equals("https", ignoreCase = true)) {
            return chain.proceed(request)
        }

        // 2. Find configured profiles owning this host:port (any scheme).
        val cache = runCatching(profileLookupCache)
            .getOrNull()
        cache?.awaitLoadedBlocking()
        val candidates = cache?.findParsedCandidatesByHostPort(url.host, url.port).orEmpty()

        // 3. No configured server owns this host: plain HTTP is refused.
        if (candidates.isEmpty()) {
            throw LRRCleartextRefusedException(
                "Cleartext request refused: host does not match a configured LANraragi server."
            )
        }
        return enforceProfileBased(chain, request, url, candidates)
    }

    private fun enforceProfileBased(
        chain: Interceptor.Chain,
        request: okhttp3.Request,
        url: HttpUrl,
        candidates: List<ProfileUrlCandidate>,
    ): Response {
        // Scheme equality: pick the candidate whose configured URL is also
        // HTTP. Candidates carry their pre-parsed URL — no re-parse here.
        val match = candidates.firstOrNull {
            it.url.scheme.equals("http", ignoreCase = true)
        }
        if (match == null) {
            // Host:port matches a profile but every candidate is HTTPS —
            // request is attempting cleartext on an HTTPS-configured profile.
            throw LRRCleartextRefusedException(
                "Cleartext request refused: configured profile is HTTPS, request is HTTP."
            )
        }
        if (!cleartextPermitted(match.profile.allowCleartext, url)) {
            throw LRRCleartextRefusedException(
                "Cleartext request refused: profile does not allow plain HTTP."
            )
        }
        return chain.proceed(request)
    }

    /**
     * `allowCleartext` records only the user's consent (audit C27, ruling
     * R11); LAN hosts need none, exactly as in [ServerConnector.connectWithFallback].
     */
    private fun cleartextPermitted(consented: Boolean, url: HttpUrl): Boolean =
        consented || LRRUrlHelper.isLanAddress(url.toString())
}
