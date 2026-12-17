package com.lanraragi.reader.ui.scene.gallery.list

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.client.api.LRRTagCache
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.stubAppModule
import com.lanraragi.reader.stubClientModule
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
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
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The search bar fetches nothing (architecture rule D8d): the list's
 * ViewModel warms the tag cache behind its suggestions, once while stale.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class GalleryListViewModelTagSuggestionsTest {

    private lateinit var server: MockWebServer
    private lateinit var tagCache: LRRTagCache

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        val ctx: Context = ApplicationProvider.getApplicationContext()
        Settings.initialize(ctx)
        server = MockWebServer()
        server.start()
        SecureCredentialStore.initialize(ctx)
        SecureCredentialStore.initializeForTesting(ctx.getSharedPreferences("tag_warm_test", Context.MODE_PRIVATE))
        val client = OkHttpClient.Builder().readTimeout(5, TimeUnit.SECONDS).build()
        tagCache = LRRTagCache { client }
        ServiceRegistry.initializeForTest(
            network = stubNetworkModule(client, File(ctx.cacheDir, "tag-warm-test")),
            client = stubClientModule(tagCache),
            app = stubAppModule(ctx),
        )
        installActiveServer(server.url("").toString().removeSuffix("/"))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        SecureCredentialStore.clear()
        server.shutdown()
    }

    @Test
    fun warmTagSuggestions_fetchesOnceWhileStaleAndNotWhenFresh() = runBlocking {
        server.enqueue(MockResponse().setBody("""[{"namespace":"artist","text":"john","weight":3}]"""))
        val vm = GalleryListViewModel()

        vm.warmTagSuggestions()
        vm.warmTagSuggestions()

        assertEquals(1, server.requestCount)
        assertEquals("/api/database/stats", server.takeRequest(2, TimeUnit.SECONDS)!!.requestUrl!!.encodedPath)
        assertEquals(listOf("john"), tagCache.suggest("john").map { it.text })
    }
}
