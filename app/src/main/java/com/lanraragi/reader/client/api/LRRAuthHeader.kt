package com.lanraragi.reader.client.api

import android.util.Base64

/**
 * The single LANraragi authorization header value: `Bearer Base64(apiKey)`
 * with [Base64.NO_WRAP] so the token stays on one line. Shared by
 * [com.lanraragi.reader.server.LRRAuthInterceptor] and the connection-test probe
 * ([LRRServerApi.getServerInfo]) so the wire format can never drift.
 */
internal fun bearerAuthHeaderValue(apiKey: String): String {
    val token = Base64.encodeToString(apiKey.toByteArray(Charsets.UTF_8), Base64.NO_WRAP)
    return "Bearer $token"
}
