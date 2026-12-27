package com.lanraragi.reader.ui.scene.gallery.detail

import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.cover.PageThumbnailCache
import com.lanraragi.reader.cover.PageThumbnailRepository
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.installProfiles
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.stubDataModule
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.ui.scene.gallery.detail.PageThumbnailsViewModel.ErrorTier
import com.lanraragi.reader.ui.scene.gallery.detail.PageThumbnailsViewModel.PageState
import com.lanraragi.reader.ui.scene.gallery.detail.PageThumbnailsViewModel.State
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.cancel
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import okio.ByteString.Companion.decodeBase64
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Audit 2026-12-18 T-27 / V-G6: the page-thumbnail grid under the detail
 * page. The page list comes from the archive's own server, a tile is ready
 * when its bitmap is in [PageThumbnailCache] and absent from the state map,
 * a refused tile stays failed until the user retries it, and tiles scrolled
 * away stop loading.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class PageThumbnailsViewModelTest {

    @get:Rule
    val appState = AppStateResetRule()

    /** The server the archive lives on; every request it gets, as "path?query". */
    private class Lrr : Dispatcher() {
        val requests = CopyOnWriteArrayList<String>()

        @Volatile var filesStatus = 200

        @Volatile var infoStatus = 200

        @Volatile var thumbnailStatus = 200

        /** Holds thumbnail answers so a test can look at the state while they load. */
        @Volatile var thumbnailGate: CountDownLatch? = null

        fun thumbnailRequests() = requests.filter { "/thumbnail" in it }

        override fun dispatch(request: RecordedRequest): MockResponse {
            val path = request.path.orEmpty()
            requests += path
            return when {
                path.endsWith("/files") ->
                    if (filesStatus == 200) MockResponse().setBody("""{"pages":["p1","p2","p3"]}""")
                    else MockResponse().setResponseCode(filesStatus)
                path == "/api/info" -> MockResponse().setResponseCode(infoStatus).setBody("""{"name":"x"}""")
                "/thumbnail" in path -> {
                    thumbnailGate?.await(GATE_SECONDS, TimeUnit.SECONDS)
                    when (thumbnailStatus) {
                        200 -> MockResponse().setBody(Buffer().write(ONE_PIXEL_PNG.decodeBase64()!!))
                        202 -> MockResponse().setResponseCode(202).setBody("""{"job":1}""")
                        else -> MockResponse().setResponseCode(thumbnailStatus)
                    }
                }
                else -> MockResponse().setResponseCode(404)
            }
        }
    }

    private val sourceLrr = Lrr()
    private val activeLrr = Lrr()
    private lateinit var source: MockWebServer
    private lateinit var active: MockWebServer
    private val models = ArrayList<PageThumbnailsViewModel>()

    @Before
    fun setUp() {
        PageThumbnailCache.clearCache()
        source = MockWebServer().apply { dispatcher = sourceLrr; start() }
        active = MockWebServer().apply { dispatcher = activeLrr; start() }
        val client = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
        ServiceRegistry.initializeForTest(CoroutineModule(), network = stubNetworkModule(client), data = stubDataModule())
        installProfiles(
            ServerProfile(ACTIVE, "Active", active.url("").toString().removeSuffix("/"), true, true),
            ServerProfile(SOURCE, "Source", source.url("").toString().removeSuffix("/"), false, true),
        )
    }

    @After
    fun tearDown() {
        sourceLrr.thumbnailGate?.countDown()
        models.forEach { it.viewModelScope.cancel() }
        awaitUntil(message = "a thumbnail fetch outlived its page") { PageThumbnailRepository.inFlightCount() == 0 }
        source.shutdown()
        active.shutdown()
    }

    private fun model() = PageThumbnailsViewModel(
        exceptionHandler = CoroutineExceptionHandler { _, e -> throw AssertionError("unexpected failure", e) },
    ).also { models += it }

    /** A grid that has loaded [arcid]'s three pages from the source server. */
    private fun loaded(arcid: String = ARCID): PageThumbnailsViewModel = model().also { vm ->
        vm.start(arcid, SOURCE)
        awaitUntil { vm.state.value == State.Loaded(3) }
    }

    @Test
    fun aPage_isLoadedFromTheArchivesOwnServer_andIsReadyOnceItsBitmapIsCached() {
        val vm = loaded()
        assertEquals(listOf("/api/archives/$ARCID/files"), sourceLrr.requests.toList())
        val gate = CountDownLatch(1).also { sourceLrr.thumbnailGate = it }

        vm.requestPage(1)
        assertEquals(mapOf(1 to PageState.Loading), vm.pageStates.value)
        // Asked again while it loads: still one request.
        vm.requestPage(1)
        gate.countDown()

        awaitUntil { vm.pageStates.value.isEmpty() }
        assertNotNull(vm.cached(1))
        // LANraragi numbers page thumbnails from 1, and without the flag it answers with the cover.
        assertEquals(listOf("/api/archives/$ARCID/thumbnail?page=2&no_fallback=true"), sourceLrr.thumbnailRequests())
        // A cached page is never fetched again.
        vm.requestPage(1)
        assertTrue(vm.pageStates.value.isEmpty())
        assertTrue("the active server was asked: ${activeLrr.requests}", activeLrr.requests.isEmpty())
    }

    @Test
    fun aRefusedPage_staysFailed_untilTheUserRetriesIt() {
        val vm = loaded()
        sourceLrr.thumbnailStatus = 404

        vm.requestPage(0)
        awaitUntil { vm.pageStates.value == mapOf(0 to PageState.Failed) }
        // Scrolling over the failed tile again must not hammer the server.
        vm.requestPage(0)
        assertEquals(mapOf(0 to PageState.Failed), vm.pageStates.value)
        // Retrying a page that did not fail does nothing.
        vm.retryPage(2)
        assertEquals(mapOf(0 to PageState.Failed), vm.pageStates.value)
        assertEquals(1, sourceLrr.thumbnailRequests().size)

        sourceLrr.thumbnailStatus = 200
        vm.retryPage(0)
        awaitUntil { vm.pageStates.value.isEmpty() && vm.cached(0) != null }
        assertEquals(2, sourceLrr.thumbnailRequests().size)
    }

    @Test
    fun pagesOutsideTheList_orAskedBeforeItLoaded_areIgnored() {
        val idle = model()
        idle.requestPage(0)
        assertTrue(idle.pageStates.value.isEmpty())

        val vm = loaded()
        vm.requestPage(3)
        vm.requestPage(-1)
        assertTrue(vm.pageStates.value.isEmpty())
    }

    @Test
    fun pagesScrolledAway_stopLoading_andCanBeAskedForAgain() {
        val vm = loaded()
        // "Still generating": the pages keep polling until they are dropped.
        sourceLrr.thumbnailStatus = 202
        vm.requestPage(0)
        vm.requestPage(2)
        assertEquals(mapOf(0 to PageState.Loading, 2 to PageState.Loading), vm.pageStates.value)
        awaitUntil(message = "the two fetches never started") { PageThumbnailRepository.inFlightCount() == 2 }

        vm.retainWindow(2..2)

        assertEquals(mapOf(2 to PageState.Loading), vm.pageStates.value)
        // Not only gone from the grid's state: the fetch itself is given up.
        awaitUntil(message = "the fetch of the page scrolled away kept running") {
            PageThumbnailRepository.inFlightCount() == 1
        }

        vm.requestPage(0)
        assertEquals(mapOf(0 to PageState.Loading, 2 to PageState.Loading), vm.pageStates.value)
        awaitUntil(message = "the page asked for again was not fetched") { PageThumbnailRepository.inFlightCount() == 2 }
    }

    @Test
    fun aFailedPageList_tellsADeletedArchiveFromAnUnreachableServer() {
        fun tierFor(arcid: String, profileId: Long = SOURCE): ErrorTier {
            val vm = model()
            vm.start(arcid, profileId)
            awaitUntil { vm.state.value is State.Error }
            return (vm.state.value as State.Error).tier
        }

        sourceLrr.filesStatus = 404
        assertEquals("the server answers, the archive does not", ErrorTier.DELETED, tierFor("1".repeat(40)))
        sourceLrr.infoStatus = 502
        assertEquals("a proxy answering for a dead server", ErrorTier.UNREACHABLE, tierFor("2".repeat(40)))
        assertEquals("the archive's server profile was deleted", ErrorTier.UNREACHABLE, tierFor("4".repeat(40), 99L))
        source.shutdown()
        assertEquals(ErrorTier.UNREACHABLE, tierFor("5".repeat(40)))
    }

    @Test
    fun identicalArchiveIdsOnTwoProfilesNeverShareImages() {
        val vm = loaded()
        vm.requestPage(0)
        awaitUntil { vm.cached(0) != null }
        vm.start(ARCID, ACTIVE)
        assertEquals(null, vm.cached(0))
        awaitUntil { vm.state.value is PageThumbnailsViewModel.State.Loaded }
        vm.requestPage(0)
        awaitUntil { vm.cached(0) != null }
        assertEquals(1, activeLrr.thumbnailRequests().size)
        assertEquals(1, sourceLrr.thumbnailRequests().size)
    }

    @Test
    fun openingAnotherArchive_startsOver_whileTheSameArchiveKeepsItsTiles() {
        val vm = loaded()
        sourceLrr.thumbnailStatus = 404
        vm.requestPage(0)
        awaitUntil { vm.pageStates.value == mapOf(0 to PageState.Failed) }

        // A re-created view starts the same archive again: nothing is reset.
        vm.start(ARCID, SOURCE)
        assertEquals(State.Loaded(3), vm.state.value)
        assertEquals(mapOf(0 to PageState.Failed), vm.pageStates.value)

        vm.start(OTHER, SOURCE)
        assertTrue(vm.pageStates.value.isEmpty())
        awaitUntil { vm.state.value == State.Loaded(3) }
        sourceLrr.thumbnailStatus = 200
        vm.requestPage(0)
        awaitUntil { vm.cached(0) != null }
        assertEquals("/api/archives/$OTHER/thumbnail?page=1&no_fallback=true", sourceLrr.thumbnailRequests().last())
    }

    private companion object {
        const val ACTIVE = 1L
        const val SOURCE = 2L
        const val GATE_SECONDS = 10L
        val ARCID = "a".repeat(40)
        val OTHER = "b".repeat(40)
        const val ONE_PIXEL_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg=="
    }
}
