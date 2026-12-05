package com.lanraragi.reader.client.api

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URI

/**
 * Shared URL utilities for LANraragi server addresses.
 *
 * Centralises protocol detection, normalisation and the LAN / cleartext
 * predicates so every entry point behaves consistently. Connecting to a
 * candidate server (HTTPS first, HTTP fallback) is server.ServerConnector.
 */
object LRRUrlHelper {

    // ─────────────────────────────────────────────
    //  URL normalisation
    // ─────────────────────────────────────────────

    /**
     * Trim whitespace and remove trailing slashes.
     */
    @JvmStatic
    fun normalizeUrl(input: String): String {
        var url = input.trim()
        while (url.endsWith("/")) {
            url = url.substring(0, url.length - 1)
        }
        return url
    }

    /**
     * @return true if the input already starts with `http://` or `https://`.
     */
    @JvmStatic
    fun hasExplicitScheme(input: String): Boolean {
        val lower = input.lowercase()
        return lower.startsWith("http://") || lower.startsWith("https://")
    }

    // ─────────────────────────────────────────────
    //  LAN detection
    // ─────────────────────────────────────────────

    /**
     * True when [url] is plain HTTP: the API key travels unencrypted, which
     * the server list and the drawer header show (audit C27, ruling R11).
     */
    @JvmStatic
    fun isUnencrypted(url: String): Boolean = url.trim().lowercase().startsWith("http://")

    /**
     * True when [a] and [b] name the same server: host, written port and base
     * path, whatever their scheme (the cleartext gate governs that). A stored
     * API key is offered only to the address it was entered for (audit
     * 2026-11-30 F-04). The base path counts as it does for the key's scope in
     * [LRRAuthInterceptor] (`https://nas/lrr-a` and `https://nas/lrr-b` are two
     * instances). A port equal to its scheme's default counts as no port, so
     * `http://h` and `https://h` match while `https://h` and `https://h:8443`
     * do not; an address without a scheme is read as `http://`. An unreadable
     * address matches nothing.
     */
    @JvmStatic
    fun sameServerAddress(a: String, b: String): Boolean {
        val x = parseServerAddress(a) ?: return false
        val y = parseServerAddress(b) ?: return false
        return x.host == y.host && explicitPort(x) == explicitPort(y) && basePath(x) == basePath(y)
    }

    private fun parseServerAddress(url: String): HttpUrl? {
        val trimmed = url.trim()
        return (if (hasExplicitScheme(trimmed)) trimmed else "http://$trimmed").toHttpUrlOrNull()
    }

    private fun explicitPort(url: HttpUrl): Int? = url.port.takeIf { it != HttpUrl.defaultPort(url.scheme) }

    /**
     * Check if the URL points to a private / LAN address.
     *
     * A host counts as LAN only when it is `localhost`, an mDNS `*.local`
     * name (resolvable on the local link only), or a **numeric IP literal**
     * inside a private range. A hostname that merely *starts with* a private
     * prefix (e.g. `192.168.evil.com`) is a public DNS name and is NOT LAN —
     * treating it as LAN would let the cleartext gate leak the API key to an
     * attacker-controlled host.
     */
    @JvmStatic
    fun isLanAddress(url: String): Boolean {
        return try {
            val host = URI.create(url).host?.lowercase() ?: return false

            // mDNS names resolve on the local link only.
            if (host == "localhost" || host.endsWith(".local")) {
                return true
            }
            // URI.getHost() wraps IPv6 literals in brackets.
            if (host.startsWith("[") && host.endsWith("]")) {
                return isPrivateIpv6(host.substring(1, host.length - 1))
            }
            val octets = parseIpv4Literal(host) ?: return false
            isPrivateIpv4(octets)
        } catch (_: Exception) {
            false
        }
    }

    /**
     * Parse [host] as a strict dotted-quad IPv4 literal (four ASCII-digit
     * octets in 0..255). Returns null for anything else — including hostnames
     * that happen to start with digits.
     */
    private fun parseIpv4Literal(host: String): IntArray? {
        val parts = host.split(".")
        if (parts.size != 4) return null
        val octets = IntArray(4)
        for (i in 0..3) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || part.any { it !in '0'..'9' }) {
                return null
            }
            // Reject leading-zero octets: a BSD-lineage resolver (inet_aton)
            // reads them as OCTAL, so a decimal parse here would classify a
            // different host than the socket connects to — e.g. "010.0.0.1"
            // parses to 10.x (private) while the resolver dials 8.0.0.1 (WAN).
            if (part.length > 1 && part[0] == '0') return null
            val value = part.toInt()
            if (value !in 0..255) return null
            octets[i] = value
        }
        return octets
    }

    private fun isPrivateIpv4(o: IntArray): Boolean = when {
        o[0] == 10 -> true                          // 10.0.0.0/8
        o[0] == 127 -> true                         // loopback 127.0.0.0/8
        o[0] == 192 && o[1] == 168 -> true          // 192.168.0.0/16
        o[0] == 172 && o[1] in 16..31 -> true       // 172.16.0.0/12
        o[0] == 169 && o[1] == 254 -> true          // link-local 169.254.0.0/16
        o[0] == 100 && o[1] in 64..127 -> true      // CGNAT / Tailscale 100.64.0.0/10
        else -> false
    }

    /**
     * Classify a bracket-stripped IPv6 literal as private/LAN by parsing it to
     * its 16 bytes and checking byte ranges, so compression and casing cannot
     * fool a string-prefix match. Covers loopback (`::1`), unique-local
     * (fc00::/7), link-local (fe80::/10), and an IPv4-mapped tail
     * (`::ffff:a.b.c.d`) whose embedded IPv4 is private. A zone id (`%eth0`)
     * is ignored; anything unparseable returns false.
     */
    @Suppress("ReturnCount")
    private fun isPrivateIpv6(addr: String): Boolean {
        val bytes = parseIpv6Literal(addr.substringBefore('%')) ?: return false
        // IPv4-mapped ::ffff:a.b.c.d — classify the embedded IPv4.
        if ((0..9).all { bytes[it].toInt() == 0 } &&
            (bytes[10].toInt() and 0xFF) == 0xFF && (bytes[11].toInt() and 0xFF) == 0xFF
        ) {
            return isPrivateIpv4(
                intArrayOf(
                    bytes[12].toInt() and 0xFF, bytes[13].toInt() and 0xFF,
                    bytes[14].toInt() and 0xFF, bytes[15].toInt() and 0xFF
                )
            )
        }
        // loopback ::1
        if ((0..14).all { bytes[it].toInt() == 0 } && bytes[15].toInt() == 1) return true
        val first = bytes[0].toInt() and 0xFF
        // unique-local fc00::/7 (first byte 0xfc or 0xfd)
        if (first and 0xFE == 0xFC) return true
        // link-local fe80::/10 (first byte 0xfe, next two bits = 10)
        if (first == 0xFE && (bytes[1].toInt() and 0xC0) == 0x80) return true
        return false
    }

    /**
     * Parse a bracket- and zone-stripped IPv6 literal into its 16 bytes, or
     * null if it is not a well-formed literal. Handles a single `::`
     * compression run and an optional trailing IPv4-mapped group.
     */
    @Suppress("ReturnCount")
    private fun parseIpv6Literal(addr: String): ByteArray? {
        if (addr.isEmpty()) return null
        // At most one "::" compression run.
        if (addr.indexOf("::") != addr.lastIndexOf("::")) return null
        val compressAt = addr.indexOf("::")
        val head = if (compressAt < 0) addr else addr.substring(0, compressAt)
        val tail = if (compressAt < 0) "" else addr.substring(compressAt + 2)

        val headBytes = groupsToBytes(if (head.isEmpty()) emptyList() else head.split(":"))
            ?: return null
        val tailBytes = groupsToBytes(if (tail.isEmpty()) emptyList() else tail.split(":"))
            ?: return null

        if (compressAt < 0) {
            return if (headBytes.size == 16) headBytes else null
        }
        val zeros = 16 - headBytes.size - tailBytes.size
        if (zeros < 0) return null
        return ByteArray(16).also { out ->
            var p = 0
            headBytes.forEach { out[p++] = it }
            p += zeros
            tailBytes.forEach { out[p++] = it }
        }
    }

    /** Expand IPv6 hextet groups (optional trailing IPv4 group) to bytes. */
    @Suppress("ReturnCount")
    private fun groupsToBytes(groups: List<String>): ByteArray? {
        val out = ArrayList<Byte>(16)
        for ((idx, g) in groups.withIndex()) {
            if (g.contains(".")) {
                // An IPv4-mapped group is only valid as the final group.
                if (idx != groups.size - 1) return null
                val v4 = parseIpv4Literal(g) ?: return null
                v4.forEach { out.add(it.toByte()) }
            } else {
                if (g.isEmpty() || g.length > 4 || g.any { Character.digit(it, 16) < 0 }) {
                    return null
                }
                val v = g.toInt(16)
                out.add((v ushr 8).toByte())
                out.add((v and 0xFF).toByte())
            }
        }
        return out.toByteArray()
    }

    /**
     * True when [url] is a plain-HTTP address to a host that is not a
     * private/LAN IP — i.e. sending the API key to it would put the key on the
     * cleartext WAN. The per-profile `allowCleartext` opt-in (or HTTPS) is the
     * intended escape hatch. Single source of truth for the cleartext-WAN
     * predicate shared by [com.lanraragi.reader.server.ServerConnector.connectWithFallback]'s gate, ServerConfig's
     * post-success warning, and ServerListScene's switch/add warnings.
     */
    @JvmStatic
    fun isInsecureWanUrl(url: String): Boolean =
        url.lowercase().startsWith("http://") && !isLanAddress(url)

}

/** A profile URL's path without its trailing slash ("" for the root). */
internal fun basePath(url: HttpUrl): String = url.encodedPath.trimEnd('/')
