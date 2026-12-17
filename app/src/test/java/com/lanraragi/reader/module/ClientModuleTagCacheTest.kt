package com.lanraragi.reader.module

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** How [ClientModule] wires the app's tag cache. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ClientModuleTagCacheTest {

    private val server = MockWebServer()

    @Before
    fun setUp() {
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        server.start()
    }

    @After
    fun tearDown() = server.shutdown()

    /** The stats of a large library outlast the shared client's 30 s call cap; a switch must drop them. */
    @Test
    fun `tags come over the large-file client and a profile switch drops them`() {
        ServiceRegistry.initializeForTest()
        val largeFiles = OkHttpClient()
        val network = object : INetworkModule by stubNetworkModule() {
            override val largeFileClient = largeFiles
        }
        val cache = ClientModule(ApplicationProvider.getApplicationContext<Context>(), network).tagCache
        runBlocking { cache.getTags { server.url("/").toString() } }
        assertEquals(listOf("john"), cache.suggest("john").map { it.text })

        ServiceRegistry.clearAllCaches()

        assertEquals(emptyList<String>(), cache.suggest("john").map { it.text })
    }
}
