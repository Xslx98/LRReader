package com.lanraragi.reader.module

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.Settings
import com.lanraragi.reader.awaitRequest
import com.lanraragi.reader.client.api.LRRCleartextRefusedException
import com.lanraragi.reader.client.api.bearerAuthHeaderValue
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.server.ServerTrust
import com.lanraragi.reader.server.untrustedCertificateIn
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.InetAddress

/**
 * The client [NetworkModule] really builds carries the key and the cleartext
 * gate, and applies the gate to every hop: a redirect is a new hop, which
 * only a network interceptor sees.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class NetworkModuleSecurityChainTest {

    @get:Rule val appState = AppStateResetRule()

    private val configured = MockWebServer()
    private val elsewhere = MockWebServer()
    private lateinit var module: NetworkModule
    private lateinit var client: OkHttpClient

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        Settings.initialize(ctx)
        configured.start()
        elsewhere.start()
        installActiveServer("http://${configured.hostName}:${configured.port}", apiKey = "profile-key")
        // The production client; only name resolution is replaced, so that a
        // public host name reaches the second local server.
        module = NetworkModule(ctx)
        client = module.okHttpClient.reachingThePublicHost()
    }

    private fun OkHttpClient.reachingThePublicHost(): OkHttpClient = newBuilder()
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> =
                if (hostname == PUBLIC_HOST) listOf(InetAddress.getByName(elsewhere.hostName)) else Dns.SYSTEM.lookup(hostname)
        })
        .build()

    /** The clients the module derives for requests to the user's server, by name. */
    private fun derivedClients(): Map<String, OkHttpClient> = mapOf(
        "longReadClient" to module.longReadClient,
        "uploadClient" to module.uploadClient,
        "pageStreamClient" to module.pageStreamClient,
        "thumbFetchClient" to module.thumbFetchClient,
        "largeFileClient" to module.largeFileClient,
    ).mapValues { it.value.reachingThePublicHost() }

    @After
    fun tearDown() {
        configured.shutdown()
        elsewhere.shutdown()
    }

    private fun get(path: String, with: OkHttpClient = client) =
        with.newCall(Request.Builder().url(configured.url(path)).build()).execute().use { it.code }

    @Test
    fun `a request to the configured server carries its key`() {
        configured.enqueue(MockResponse().setBody("{}"))

        assertEquals(200, get("/api/info"))

        assertEquals(bearerAuthHeaderValue("profile-key"), configured.awaitRequest().getHeader("Authorization"))
    }

    @Test
    fun `a redirect to plain HTTP on another host is refused before any request`() {
        configured.enqueue(
            MockResponse().setResponseCode(302).setHeader("Location", "http://$PUBLIC_HOST:${elsewhere.port}/api/info")
        )
        elsewhere.enqueue(MockResponse().setBody("{}"))

        try {
            get("/api/info")
            fail("the redirected hop must be refused")
        } catch (expected: LRRCleartextRefusedException) {
            // the hop never left
        }

        assertEquals(0, elsewhere.requestCount)
    }

    /**
     * The key is decided per hop too: a redirect that leaves the profile's
     * base path (another app on the same host) goes out without it. An
     * application interceptor would put the key on the call's own request,
     * and OkHttp keeps that header across a same-host redirect.
     */
    @Test
    fun `a redirect out of the server's base path on the same host carries no key`() {
        installActiveServer("http://${configured.hostName}:${configured.port}/lrr-a", apiKey = "profile-key")
        configured.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "/other-app/info"))
        configured.enqueue(MockResponse().setBody("{}"))

        assertEquals(200, get("/lrr-a/api/info"))

        assertEquals(bearerAuthHeaderValue("profile-key"), configured.awaitRequest().getHeader("Authorization"))
        val redirected = configured.awaitRequest()
        assertEquals("/other-app/info", redirected.path)
        assertEquals(null, redirected.getHeader("Authorization"))
    }

    @Test
    fun `every derived client carries the key to the configured server`() {
        for ((name, derived) in derivedClients()) {
            configured.enqueue(MockResponse().setBody("{}"))

            assertEquals(name, 200, get("/api/info", derived))

            assertEquals(name, bearerAuthHeaderValue("profile-key"), configured.awaitRequest().getHeader("Authorization"))
        }
    }

    @Test
    fun `every derived client refuses a redirect to plain HTTP on another host`() {
        for ((name, derived) in derivedClients()) {
            configured.enqueue(
                MockResponse().setResponseCode(302).setHeader("Location", "http://$PUBLIC_HOST:${elsewhere.port}/api/info")
            )

            try {
                get("/api/info", derived)
                fail("$name: the redirected hop must be refused")
            } catch (expected: LRRCleartextRefusedException) {
                // the hop never left
            }

            assertEquals(name, 0, elsewhere.requestCount)
        }
    }

    /**
     * The cleartext gate answers before the auth interceptor: a downgrade
     * of an HTTPS server is reported as refused plain HTTP. With the two
     * the other way round the auth interceptor's scheme check would answer.
     */
    @Test
    fun `an HTTPS server redirecting to plain HTTP on itself is refused by the cleartext gate`() {
        val secure = MockWebServer()
        val certificate = HeldCertificate.Builder()
            .addSubjectAlternativeName("127.0.0.1")
            .addSubjectAlternativeName("localhost")
            .build()
        secure.useHttps(HandshakeCertificates.Builder().heldCertificate(certificate).build().sslSocketFactory(), false)
        secure.start()
        try {
            installActiveServer("https://${secure.hostName}:${secure.port}", apiKey = "profile-key")
            val info = Request.Builder().url(secure.url("/api/info")).build()
            // Self-signed: trust it the way the user does, from the refused handshake.
            val refused = try {
                client.newCall(info).execute().close()
                null
            } catch (e: IOException) {
                e
            }
            ServerTrust.trust(untrustedCertificateIn(refused!!, secure.hostName, secure.port)!!)
            secure.enqueue(
                MockResponse().setResponseCode(302).setHeader("Location", "http://${secure.hostName}:${secure.port}/api/info")
            )

            try {
                client.newCall(info).execute().close()
                fail("the plain-HTTP hop must be refused")
            } catch (expected: LRRCleartextRefusedException) {
                // the hop never left
            }

            assertEquals("only the HTTPS request reached the server", 1, secure.requestCount)
        } finally {
            secure.shutdown()
        }
    }

    private companion object {
        const val PUBLIC_HOST = "lrr.example.com"
    }
}
