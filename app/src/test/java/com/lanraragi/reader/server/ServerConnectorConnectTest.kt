/*
 * Copyright 2026 The LRReader Authors.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 */
package com.lanraragi.reader.server

import com.lanraragi.reader.client.api.bearerAuthHeaderValue
import com.lanraragi.reader.client.api.LRRCleartextRefusedException
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.awaitRequest
import android.content.Context
import android.util.Base64
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.module.NetworkMonitor
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

/**
 * NET-7: connectWithFallback must never touch the global active server URL —
 * probes are self-contained (explicit Bearer header, stripped test client).
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class ServerConnectorConnectTest {

    private lateinit var server: MockWebServer
    private val client = OkHttpClient.Builder()
        .connectTimeout(2, TimeUnit.SECONDS)
        .readTimeout(2, TimeUnit.SECONDS)
        .build()

    private val infoJson =
        """{"name":"T","version":"0.9.8","archives_per_page":100}"""

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        SecureCredentialStore.initialize(ctx)
        SecureCredentialStore.initializeForTesting(
            ctx.getSharedPreferences("lrr_url_helper_test", Context.MODE_PRIVATE)
        )
        // Suite-order robustness: neutralize any offline NetworkMonitor left
        // in ServiceRegistry by an earlier class in the sandbox (retryOnFailure
        // treats a throwing stub as online via runCatching).
        ServiceRegistry.initializeForTest(
            network = stubNetworkModule()
        )
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
        SecureCredentialStore.clear()
    }

    private fun baseUrl() = server.url("").toString().removeSuffix("/")

    private fun ServerConnector.ConnectResult.asSuccess() =
        this as ServerConnector.ConnectResult.Success
    private fun ServerConnector.ConnectResult.errorOrNull() =
        (this as? ServerConnector.ConnectResult.Failure)?.error

    @Test
    fun explicitUrl_withKey_sendsBearerAndLeavesGlobalUrlUntouched() = runBlocking {
        installActiveServer("http://prior.example.com:3000")
        server.enqueue(MockResponse().setResponseCode(200).setBody(infoJson))

        val result = ServerConnector.connectWithFallback(client, baseUrl(), "candidate-key")

        assertEquals(baseUrl(), result.asSuccess().resolvedUrl)
        val expected = "Bearer " + Base64.encodeToString(
            "candidate-key".toByteArray(Charsets.UTF_8), Base64.NO_WRAP
        )
        assertEquals(expected, server.awaitRequest().getHeader("Authorization"))
        // The whole point of NET-7:
        assertEquals("http://prior.example.com:3000", ServerSession.getServerUrl())
    }

    @Test
    fun explicitUrl_withoutKey_sendsNoAuthHeader() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(200).setBody(infoJson))
        val result = ServerConnector.connectWithFallback(client, baseUrl(), null)
        assertEquals(baseUrl(), result.asSuccess().resolvedUrl)
        assertNull(server.awaitRequest().getHeader("Authorization"))
    }

    @Test
    fun success_carriesTheIdentityTheServerReported() = runBlocking {
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"name":"Shelf","version":"0.9.8","version_name":"Ainsi","archives_per_page":50}"""
            )
        )

        val result = ServerConnector.connectWithFallback(client, baseUrl(), null).asSuccess()

        assertEquals(ServerIdentity("Shelf", "0.9.8", "Ainsi", 50), result.info)
    }

    @Test
    fun success_recordsWhatTheServerReportedForLaterCalls() = runBlocking {
        // Progress PUTs and the stats page read these instead of asking again
        // (spec: "check /api/info first"). getServerInfo itself is transport
        // and records nothing, so the probe here must.
        ServerCapabilityCache.clear()
        server.enqueue(
            MockResponse().setResponseCode(200).setBody(
                """{"name":"T","version":"0.9.81","server_tracks_progress":false,"excluded_namespaces":["Date_Added"," source ",""]}"""
            )
        )

        ServerConnector.connectWithFallback(client, baseUrl(), null).asSuccess()

        assertEquals(false, ServerCapabilityCache.tracksProgress(baseUrl()))
        assertEquals(setOf("date_added", "source"), ServerCapabilityCache.excludedNamespaces(baseUrl()))
        ServerCapabilityCache.clear()
    }

    @Test
    fun schemelessLadder_httpsFailsHttpSucceeds_globalUrlStillUntouched() = runBlocking {
        installActiveServer("http://prior.example.com:3000")
        // Schemeless 127.0.0.1:port → HTTPS attempt against the plaintext
        // MockWebServer fails the TLS handshake fast, then the LAN gate admits
        // the HTTP fallback which succeeds.
        // The ClientHello is random bytes: now and then they hold "\n\n", which
        // MockWebServer reads as a complete request and answers. A queued
        // response would go to it, leave the real fallback request waiting on an
        // empty queue until the read timeout, and fail the test (main, 12-01).
        // Only the info request gets the answer.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path?.substringBefore('?') == "/api/info") {
                    MockResponse().setResponseCode(200).setBody(infoJson)
                } else {
                    MockResponse().setResponseCode(400)
                }
        }

        val hostPort = baseUrl().removePrefix("http://")
        val result = ServerConnector.connectWithFallback(client, hostPort, "k").asSuccess()

        assertEquals("http://$hostPort", result.resolvedUrl)
        assertTrue(result.usedHttpFallback)
        assertEquals("http://prior.example.com:3000", ServerSession.getServerUrl())
    }

    @Test
    fun explicitHttps_toLanHost_failsWithoutHttpFallback() = runBlocking {
        // SEC-01: the user typed https://, so a failed TLS handshake must be
        // reported, never retried over http:// with the key. The plaintext
        // MockWebServer fails the handshake; a fallback would succeed on it.
        server.enqueue(MockResponse().setResponseCode(200).setBody(infoJson))
        val httpsUrl = "https://" + baseUrl().removePrefix("http://")

        val result = ServerConnector.connectWithFallback(client, httpsUrl, "secret", allowCleartext = true)

        val error = result.errorOrNull()
        assertTrue("explicit https must fail, got $result", error != null && error !is LRRCleartextRefusedException)
        // The TLS attempt opens a socket and MockWebServer may record its
        // ClientHello as a malformed request, depending on timing; what must
        // never arrive is a real plain-HTTP API request carrying the key.
        val httpApiRequests = generateSequence { server.takeRequest(100, TimeUnit.MILLISECONDS) }
            .filter { it.path?.startsWith("/api/") == true || it.getHeader("Authorization") != null }
            .toList()
        assertTrue("no API request may reach the server over HTTP: $httpApiRequests", httpApiRequests.isEmpty())
    }

    @Test
    fun explicitHttp_toNonLanHost_refusesBeforeSendingKey() = runBlocking {
        // An explicit http:// URL to a WAN host must be refused before any
        // request goes out — otherwise the Bearer key travels in cleartext.
        // isLanAddress is false for 198.51.100.x (TEST-NET-2), so the gate
        // fires and no socket is opened.
        val result = ServerConnector.connectWithFallback(client, "http://198.51.100.7:3000", "secret")

        assertTrue(
            "explicit WAN http must be refused",
            result.errorOrNull() is LRRCleartextRefusedException
        )
    }

    @Test
    fun explicitHttp_toLanHost_stillAllowed() = runBlocking {
        // The gate must not block legitimate LAN cleartext testing.
        server.enqueue(MockResponse().setResponseCode(200).setBody(infoJson))
        val result = ServerConnector.connectWithFallback(client, baseUrl(), "k")

        assertEquals(baseUrl(), result.asSuccess().resolvedUrl)
    }

    @Test
    fun explicitHttp_toWanHost_withAllowCleartextOptIn_bypassesGate() = runBlocking {
        // A server the user explicitly opted into plain HTTP for
        // (allowCleartext=true, the add/edit dialog toggle) must NOT be
        // gate-refused — the probe proceeds, matching what production traffic
        // does for the saved profile. Against a TEST-NET address with no
        // server it then fails with a real network error, not a cleartext
        // refusal.
        val result = ServerConnector.connectWithFallback(
            client, "http://198.51.100.7:3000", "secret", allowCleartext = true
        )

        val error = result.errorOrNull()
        assertTrue(
            "opted-in cleartext must bypass the gate",
            error != null && error !is LRRCleartextRefusedException
        )
    }

    @Test
    fun explicitHttp_toWanHost_withoutKey_stillRefusedWhenNotOptedIn() = runBlocking {
        // Deliberately NOT exempting the empty-key case: production
        // (LRRCleartextRejectionInterceptor) refuses cleartext for
        // allowCleartext=false profiles regardless of key, so admitting a
        // keyless WAN probe would only produce a profile whose traffic is
        // then blocked. Refuse unless opted in.
        val result = ServerConnector.connectWithFallback(client, "http://198.51.100.7:3000", null)

        assertTrue(result.errorOrNull() is LRRCleartextRefusedException)
    }

    // ── Schemeless input to a public host: HTTPS first, HTTP only with consent ──

    /** [client] resolving [PUBLIC_HOST] to the local plaintext server, whose HTTPS attempt fails the handshake. */
    private fun clientReachingThePublicHost() = client.newBuilder()
        .dns(object : okhttp3.Dns {
            override fun lookup(hostname: String) = listOf(java.net.InetAddress.getByName(server.hostName))
        })
        .build()

    private fun answerInfoOnly() {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.path?.substringBefore('?') == "/api/info") {
                    MockResponse().setResponseCode(200).setBody(infoJson)
                } else {
                    MockResponse().setResponseCode(400)
                }
        }
    }

    @Test
    fun schemeless_toWanHost_httpsFails_refusesTheHttpFallback() = runBlocking {
        answerInfoOnly()

        val result = ServerConnector.connectWithFallback(
            clientReachingThePublicHost(), "$PUBLIC_HOST:${server.port}", "secret"
        )

        assertTrue("got $result", result.errorOrNull() is LRRCleartextRefusedException)
        val keyed = generateSequence { server.takeRequest(100, TimeUnit.MILLISECONDS) }
            .filter { it.getHeader("Authorization") != null }
            .toList()
        assertTrue("the key must not leave over plain HTTP: $keyed", keyed.isEmpty())
    }

    @Test
    fun schemeless_toWanHost_httpsFails_fallsBackOnceTheUserAllowedPlainHttp() = runBlocking {
        answerInfoOnly()

        val result = ServerConnector.connectWithFallback(
            clientReachingThePublicHost(), "$PUBLIC_HOST:${server.port}", "secret", allowCleartext = true
        ).asSuccess()

        assertEquals("http://$PUBLIC_HOST:${server.port}", result.resolvedUrl)
        assertTrue(result.usedHttpFallback)
        // The fallback is a real, authenticated request: the key the user consented to send.
        val fallback = generateSequence { server.takeRequest(5, TimeUnit.SECONDS) }
            .first { it.path?.substringBefore('?') == "/api/info" }
        assertEquals(bearerAuthHeaderValue("secret"), fallback.getHeader("Authorization"))
    }

    private companion object {
        const val PUBLIC_HOST = "lrr.example.com"
    }
}
