package com.lanraragi.reader.ui.scene.gallery.list

import android.content.Context
import androidx.lifecycle.viewModelScope
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.ui.scene.gallery.list.GalleryListViewModel.UploadRequest
import com.lanraragi.reader.ui.scene.gallery.list.GalleryListViewModel.UploadUiState
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Audit 2026-12-18 V-G7: one upload at a time. A second tap while a file is
 * being prepared is ignored, and dismissing the progress dialog gives the
 * upload up and returns the screen to idle, ready for the next one.
 *
 * The server answers "already here" for every archive, so a finished upload
 * ends in DuplicateSkipped without a transfer.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class GalleryListViewModelUploadTest {

    @get:Rule
    val appState = AppStateResetRule()

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var server: MockWebServer
    private val requests = CopyOnWriteArrayList<String>()
    private lateinit var vm: GalleryListViewModel

    /** A picked file whose first open waits at [gate]; [opens] counts how often it was opened. */
    private class PickedFile(name: String, cacheDir: java.io.File, gated: Boolean) {
        val gate = CountDownLatch(if (gated) 1 else 0)
        val opens = AtomicInteger(0)
        val request = UploadRequest(name, cacheDir) {
            opens.incrementAndGet()
            check(gate.await(GATE_SECONDS, TimeUnit.SECONDS)) { "the test never opened the gate" }
            ByteArrayInputStream(name.toByteArray()) as InputStream
        }
    }

    private fun picked(name: String, gated: Boolean = true) = PickedFile(name, context.cacheDir, gated)

    @Before
    fun setUp() {
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.path.orEmpty()
                return MockResponse().setBody(
                    """{"arcid":"${"a".repeat(40)}","title":"t","tags":"","pagecount":1,"isnew":"false",""" +
                        """"extension":"zip","filename":"f.zip","progress":0,"lastreadtime":0,"summary":""}""",
                )
            }
        }
        server.start()
        ServiceRegistry.initializeForTest(CoroutineModule(), network = stubNetworkModule(OkHttpClient()))
        installActiveServer(server.url("").toString().removeSuffix("/"))
        vm = GalleryListViewModel()
    }

    @After
    fun tearDown() {
        vm.viewModelScope.cancel()
        server.shutdown()
    }

    private fun awaitState(message: String, wanted: (UploadUiState) -> Boolean) =
        awaitUntil(message = "$message; state is ${vm.uploadState.value}") { wanted(vm.uploadState.value) }

    @Test
    fun aSecondTapWhileAFileIsPrepared_isIgnored() {
        val first = picked("first.zip")
        val second = picked("second.zip", gated = false)
        vm.uploadArchive(first.request)
        awaitUntil(message = "the first upload never opened its file") { first.opens.get() == 1 }
        assertEquals(UploadUiState.Preparing, vm.uploadState.value)

        vm.uploadArchive(second.request)
        first.gate.countDown()

        awaitState("the first upload never finished") { it is UploadUiState.DuplicateSkipped }
        assertEquals("the second file was opened", 0, second.opens.get())
        assertEquals("one upload asks the server once: $requests", 1, requests.size)
    }

    @Test
    fun cancellingAnUpload_returnsToIdle_withoutAskingTheServer_andTheNextUploadRuns() {
        val abandoned = picked("abandoned.zip")
        vm.uploadArchive(abandoned.request)
        awaitUntil(message = "the upload never opened its file") { abandoned.opens.get() == 1 }
        assertEquals(UploadUiState.Preparing, vm.uploadState.value)

        vm.cancelUpload()
        abandoned.gate.countDown()

        awaitState("the cancelled upload never let go") { it == UploadUiState.Idle }
        assertTrue("a cancelled upload still asked the server: $requests", requests.isEmpty())

        val next = picked("next.zip", gated = false)
        vm.uploadArchive(next.request)
        awaitState("the upload after a cancelled one never ran") { it is UploadUiState.DuplicateSkipped }
        assertEquals(1, requests.size)
    }

    private companion object {
        const val GATE_SECONDS = 10L
    }
}
