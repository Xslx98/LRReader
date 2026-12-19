package com.lanraragi.reader.ui.scene.tankdetail

import androidx.lifecycle.viewModelScope
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.cover.PageThumbnailCache
import com.lanraragi.reader.cover.PageThumbnailRepository
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.ui.scene.gallery.detail.PageThumbnailsViewModel.PageState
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit

/**
 * Audit 2026-12-18 T-27 / V-G6: the tank detail page's grid of GLOBAL pages.
 * A global page is fetched and cached as (member archive, local page), so the
 * tile is shared with the member's own detail page; a member without pages
 * takes no tile.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class TankPageThumbnailsViewModelTest {

    @get:Rule
    val appState = AppStateResetRule()

    private lateinit var server: MockWebServer
    private lateinit var baseUrl: String
    private val requests = CopyOnWriteArrayList<String>()

    @Volatile
    private var thumbnailStatus = 200

    private lateinit var vm: TankPageThumbnailsViewModel

    @Before
    fun setUp() {
        PageThumbnailCache.clearCache()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                requests += request.path.orEmpty()
                return when (thumbnailStatus) {
                    200 -> MockResponse().setBody(Buffer().write(ONE_PIXEL_PNG.decodeBase64()!!))
                    202 -> MockResponse().setResponseCode(202).setBody("""{"job":1}""")
                    else -> MockResponse().setResponseCode(thumbnailStatus)
                }
            }
        }
        server.start()
        baseUrl = server.url("").toString().removeSuffix("/")
        val client = OkHttpClient.Builder().connectTimeout(2, TimeUnit.SECONDS).readTimeout(5, TimeUnit.SECONDS).build()
        ServiceRegistry.initializeForTest(CoroutineModule(), network = stubNetworkModule(client))
        vm = TankPageThumbnailsViewModel(
            exceptionHandler = CoroutineExceptionHandler { _, e -> throw AssertionError("unexpected failure", e) },
        )
    }

    @After
    fun tearDown() {
        vm.viewModelScope.cancel()
        awaitUntil(message = "a thumbnail fetch outlived its page") { PageThumbnailRepository.inFlightCount() == 0 }
        server.shutdown()
    }

    private fun member(arcid: String, pages: Int) = Archive(
        arcid = arcid, title = arcid, tags = emptyMap(), pagecount = pages, progress = 0, extension = "zip",
        filename = "$arcid.zip", thumbnailUrl = "", rating = 0f, isnew = false, lastreadtime = 0L, summary = null,
        serverProfileId = 0L,
    )

    /** Ten pages, an empty member, five pages: global pages 0..14. */
    private val members = listOf(member(FIRST, 10), member(EMPTY, 0), member(LAST, 5))

    @Test
    fun aGlobalPage_isFetchedAndCachedAsItsMembersOwnPage() {
        vm.start(members, baseUrl)
        assertEquals(15, vm.layout.value!!.totalPages)
        assertEquals(members[2] to 2, vm.locate(12))
        assertNull(vm.locate(15))

        vm.requestPage(12)

        awaitUntil { PageThumbnailCache.get(LAST, 2) != null && vm.pageStates.value.isEmpty() }
        assertEquals(listOf("/api/archives/$LAST/thumbnail?page=3&no_fallback=true"), requests.toList())
        // Cached, and nothing past the last page or before the first exists.
        vm.requestPage(12)
        vm.requestPage(15)
        vm.requestPage(-1)
        assertTrue(vm.pageStates.value.isEmpty())
    }

    @Test
    fun aRefusedPage_staysFailed_untilTheUserRetriesIt() {
        vm.start(members, baseUrl)
        thumbnailStatus = 404

        vm.requestPage(9)
        awaitUntil { vm.pageStates.value == mapOf(9 to PageState.Failed) }
        vm.requestPage(9)
        vm.retryPage(3)
        assertEquals(mapOf(9 to PageState.Failed), vm.pageStates.value)
        assertEquals(listOf("/api/archives/$FIRST/thumbnail?page=10&no_fallback=true"), requests.toList())

        thumbnailStatus = 200
        vm.retryPage(9)
        awaitUntil { vm.pageStates.value.isEmpty() && PageThumbnailCache.get(FIRST, 9) != null }
        assertEquals(2, requests.size)
    }

    @Test
    fun pagesScrolledAway_stopLoading_andCanBeAskedForAgain() {
        vm.start(members, baseUrl)
        // "Still generating": the pages keep polling until they are dropped.
        thumbnailStatus = 202
        vm.requestPage(0)
        vm.requestPage(14)
        assertEquals(mapOf(0 to PageState.Loading, 14 to PageState.Loading), vm.pageStates.value)
        awaitUntil(message = "the two fetches never started") { PageThumbnailRepository.inFlightCount() == 2 }

        vm.retainWindow(14..14)

        assertEquals(mapOf(14 to PageState.Loading), vm.pageStates.value)
        // Not only gone from the grid's state: the fetch itself is given up.
        awaitUntil(message = "the fetch of the page scrolled away kept running") {
            PageThumbnailRepository.inFlightCount() == 1
        }

        vm.requestPage(0)
        assertEquals(mapOf(0 to PageState.Loading, 14 to PageState.Loading), vm.pageStates.value)
        awaitUntil(message = "the page asked for again was not fetched") { PageThumbnailRepository.inFlightCount() == 2 }
    }

    @Test
    fun aRebindWithTheSameMembers_keepsTheTiles_andChangedMembersStartOver() {
        vm.start(members, baseUrl)
        thumbnailStatus = 404
        vm.requestPage(0)
        awaitUntil { vm.pageStates.value == mapOf(0 to PageState.Failed) }
        val layout = vm.layout.value

        vm.start(members.toList(), baseUrl)
        assertEquals(mapOf(0 to PageState.Failed), vm.pageStates.value)
        assertTrue("the grid was rebuilt", layout === vm.layout.value)

        // The first member lost a page: every later global page moved.
        vm.start(listOf(member(FIRST, 9), member(LAST, 5)), baseUrl)
        assertTrue(vm.pageStates.value.isEmpty())
        assertEquals(14, vm.layout.value!!.totalPages)
        thumbnailStatus = 200
        vm.requestPage(9)
        awaitUntil(message = "global page 9 is no longer the second member's first page") {
            PageThumbnailCache.get(LAST, 0) != null
        }
    }

    private companion object {
        val FIRST = "a".repeat(40)
        val EMPTY = "b".repeat(40)
        val LAST = "c".repeat(40)
        const val ONE_PIXEL_PNG =
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg=="
    }
}
