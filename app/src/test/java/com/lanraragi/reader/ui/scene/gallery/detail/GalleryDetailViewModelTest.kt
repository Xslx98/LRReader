package com.lanraragi.reader.ui.scene.gallery.detail

import androidx.collection.LruCache
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.server.ServerConnection
import java.util.concurrent.atomic.AtomicInteger
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.domain.ArchiveDetail
import com.lanraragi.reader.module.IDataModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.lanraragi.reader.domain.FavoriteState
import com.lanraragi.reader.archive.ArchiveRatingWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain

/** Unit tests of [GalleryDetailViewModel]; each detail scene owns its instance. */
class GalleryDetailViewModelTest {

    private fun archive(arcid: String) = Archive(
        arcid = arcid,
        title = "title-$arcid",
        tags = emptyMap(),
        pagecount = 0,
        progress = 0,
        extension = "",
        filename = "",
        thumbnailUrl = "",
        rating = 0f,
        isnew = false,
        lastreadtime = 0L,
        summary = null,
        serverProfileId = 0L,
    )

    private fun archiveDetail(arcid: String) = ArchiveDetail(
        archive = archive(arcid),
        tagGroups = emptyList(),
        language = null,
        size = null,
    )

    @Test
    fun getEffectiveArchive_prefersDetailServerProfileId_whenLoaded() {
        // After the live metadata lands, archiveDetail wins over the
        // navigation arg. The id must travel through this transition
        // intact so subsequent rate / refresh PUTs still hit the source
        // server even when the nav-arg shape diverges from the loaded
        // detail's shape.
        val vm = GalleryDetailViewModel()
        vm.setArchive(archive("xprof").copy(serverProfileId = 0L))
        vm.setArchiveDetail(
            archiveDetail("xprof").copy(
                archive = archive("xprof").copy(serverProfileId = 7L)
            )
        )

        assertEquals(7L, vm.getEffectiveArchive()?.serverProfileId)
    }

    @Test
    fun setArchiveDetail_initializesCurrentRatingFromArchive() {
        val vm = GalleryDetailViewModel()

        // setArchiveDetail seeds _currentRating from archive.rating so the
        // detail page never displays a missing rating between load and the
        // first user touch.
        val ad = archiveDetail("tok").copy(
            archive = archive("tok").copy(rating = 4.5f)
        )
        vm.setArchiveDetail(ad)
        assertEquals(4.5f, vm.currentRating.value)

        // Clearing falls back to null.
        vm.setArchiveDetail(null)
        assertNull(vm.currentRating.value)
    }

    @Test
    fun tryLoadFromCache_restoresTheFavoriteState_inANewSceneScopedViewModel() {
        // Each detail scene owns its ViewModel, so the favorite resolved on an
        // earlier visit must come from the process-wide cache, not the instance.
        val detailCache = LruCache<String, ArchiveDetail>(4)
        ServiceRegistry.initializeForTest(coroutine = null, data = detailCacheOnly(detailCache))
        val earlier = GalleryDetailViewModel()
        earlier.setArchiveDetail(archiveDetail("favTok"))
        earlier.updateFavoriteState(FavoriteState(isFavorited = true, name = "Reading"))
        detailCache.put(GalleryDetailViewModel.detailCacheKey(0L, "favTok"), archiveDetail("favTok"))

        val next = GalleryDetailViewModel()
        next.setArchive(archive("favTok"))

        assertTrue(next.tryLoadFromCache())
        assertEquals(FavoriteState(isFavorited = true, name = "Reading"), next.favoriteState.value)
    }

    @Test
    fun tryLoadFromCache_ignoresTheSameArcidCachedFromAnotherServer() {
        // An arcid is a content hash: the same file on servers 7 and 9 shares
        // it. Server 7's cached detail and heart must not paint server 9's page
        // (#94); server 7's own page still hits the cache.
        val detailCache = LruCache<String, ArchiveDetail>(4)
        ServiceRegistry.initializeForTest(coroutine = null, data = detailCacheOnly(detailCache))
        val onSeven = archive("dupTok").copy(serverProfileId = 7L, title = "on seven")
        val earlier = GalleryDetailViewModel()
        earlier.setArchive(onSeven)
        earlier.updateFavoriteState(FavoriteState(isFavorited = true, name = "Seven's"))
        detailCache.put(
            GalleryDetailViewModel.detailCacheKey(7L, "dupTok"),
            archiveDetail("dupTok").copy(archive = onSeven),
        )

        val otherServer = GalleryDetailViewModel()
        otherServer.setArchive(archive("dupTok").copy(serverProfileId = 9L))
        assertTrue(otherServer.tryLoadFromCache())
        assertNull(otherServer.archiveDetail.value)
        assertNull(otherServer.favoriteState.value)

        val sameServer = GalleryDetailViewModel()
        sameServer.setArchive(archive("dupTok").copy(serverProfileId = 7L))
        assertTrue(sameServer.tryLoadFromCache())
        assertEquals("on seven", sameServer.archiveDetail.value?.archive?.title)
        assertEquals(FavoriteState(isFavorited = true, name = "Seven's"), sameServer.favoriteState.value)
    }

    @Test
    fun opening_aCachedDetail_showsItWithoutARequest() {
        val detailCache = LruCache<String, ArchiveDetail>(4)
        ServiceRegistry.initializeForTest(coroutine = null, data = detailCacheOnly(detailCache))
        detailCache.put(GalleryDetailViewModel.detailCacheKey(0L, "cached"), archiveDetail("cached"))
        val vm = GalleryDetailViewModel()
        vm.setArchive(archive("cached"))

        vm.open("", "")

        assertEquals(DetailState.Shown(), vm.state.value)
        assertEquals("title-cached", vm.archiveDetail.value?.archive?.title)
        // Not a fetch: the download row is left alone.
        assertEquals(false, vm.syncDownloadRow())
    }

    @Test
    fun opening_withNoArchiveId_fails() {
        val vm = GalleryDetailViewModel()
        vm.open("", "")
        assertEquals(DetailState.Failed(null), vm.state.value)
    }

    /** Only [IDataModule.archiveDetailCache] is live; everything else is unreachable here. */
    private fun detailCacheOnly(cache: LruCache<String, ArchiveDetail>): IDataModule = object : IDataModule {
        override val favouriteStatusRouter get() = throw UnsupportedOperationException()
        override val downloadManager get() = throw UnsupportedOperationException()
        override val historyRepository get() = throw UnsupportedOperationException()
        override val profileRepository get() = throw UnsupportedOperationException()
        override val profileLookupCache get() = throw UnsupportedOperationException()
        override val quickSearchRepository get() = throw UnsupportedOperationException()
        override val searchHistoryRepository get() = throw UnsupportedOperationException()
        override val favoritesRepository get() = throw UnsupportedOperationException()
        override val downloadDbRepository get() = throw UnsupportedOperationException()
        override val archiveDetailCache get() = cache
        override fun clearArchiveDetailCache() = cache.evictAll()
        override val archiveFavoriteCache = LruCache<String, FavoriteState>(16)
    }

    /**
     * A detail page showing "rateTok" at two stars, whose rating write waits
     * at [server] until the test lets the server answer or fail. The write
     * runs on the writer's scope and the rollback on Main; the tests put both
     * on one test scheduler, so after runCurrent() everything that could run
     * has run (advanceUntilIdle() does not run background-scope work).
     */
    private class RatingPage(val cache: LruCache<String, ArchiveDetail>, data: IDataModule, writerScope: CoroutineScope) {
        val server = CompletableDeferred<ServerConnection>()
        val writes = AtomicInteger(0)
        val shown = ArchiveDetail(
            archive = Archive(
                arcid = "rateTok", title = "t", tags = emptyMap(), pagecount = 0, progress = 0, extension = "",
                filename = "", thumbnailUrl = "", rating = 2f, isnew = false, lastreadtime = 0L, summary = null,
                serverProfileId = 0L,
            ),
            tagGroups = emptyList(), language = null, size = null,
        )
        val key = GalleryDetailViewModel.detailCacheKey(0L, "rateTok")
        val vm = GalleryDetailViewModel(
            data = { data },
            ratingWriter = ArchiveRatingWriter(
                scope = writerScope,
                connections = { writes.incrementAndGet(); server.await() },
            ),
        )

        init {
            cache.put(key, shown)
            vm.setArchiveDetail(shown)
        }

        fun serverFails() = server.completeExceptionally(java.io.IOException("offline (test)"))
    }

    /**
     * Runs [block] with Main and the rating writer on the test's scheduler.
     * The writer's scope is the test's background scope, cancelled when the
     * test ends.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private fun ratingTest(block: suspend TestScope.(RatingPage) -> Unit) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val cache = LruCache<String, ArchiveDetail>(4)
            block(RatingPage(cache, detailCacheOnly(cache), backgroundScope))
        } finally {
            Dispatchers.resetMain()
        }
    }

    /** Every rating error the page hands to a view that starts watching now. */
    private fun TestScope.ratingErrors(page: RatingPage): List<Exception> {
        val errors = mutableListOf<Exception>()
        backgroundScope.launch { page.vm.ratingError.collect { errors += it } }
        return errors
    }

    /**
     * Audit 2026-12-18 T-16: the new rating is shown, and stored in the shared
     * detail cache the next visit reads, before the server has answered.
     */
    @Test
    fun submitRating_showsAndCachesTheNewRating_beforeTheServerAnswers() = ratingTest { page ->
        page.vm.submitRating(4f)
        runCurrent()

        // The write is on its way and still waiting for the server.
        assertEquals(1, page.writes.get())
        assertEquals(4f, page.vm.currentRating.value)
        assertEquals(4f, page.vm.archiveDetail.value?.archive?.rating)
        assertEquals(4f, page.cache.get(page.key)?.archive?.rating)
    }

    /** Zero stars is a rating like any other here: shown and written (the writer strips the tag). */
    @Test
    fun submitRating_ofZero_showsNoStars_andIsWritten() = ratingTest { page ->
        page.vm.submitRating(0f)
        runCurrent()

        assertEquals(1, page.writes.get())
        assertEquals(0f, page.vm.currentRating.value)
        assertEquals(0f, page.cache.get(page.key)?.archive?.rating)
    }

    @Test
    fun aRefusedRating_isTakenBackFromThePageAndTheCache_andReported() = ratingTest { page ->
        page.vm.submitRating(4f)
        runCurrent()

        page.serverFails()
        runCurrent()

        assertEquals(page.shown, page.cache.get(page.key))
        assertEquals(2f, page.vm.currentRating.value)
        assertEquals(page.shown, page.vm.archiveDetail.value)
        // No collector was there when it failed: the next view still gets the error, once.
        val errors = ratingErrors(page)
        runCurrent()
        assertEquals(listOf("offline (test)"), errors.map { it.message })
    }

    /** The write outlives the page's content: a failure must not paint the old archive's rating over another. */
    @Test
    fun aRefusedRating_ofAnArchiveThePageNoLongerShows_restoresOnlyTheSharedCache() = ratingTest { page ->
        page.vm.submitRating(4f)
        runCurrent()
        val next = page.shown.copy(archive = page.shown.archive.copy(arcid = "nextTok", rating = 5f))
        page.vm.setArchiveDetail(next)
        val errors = ratingErrors(page)

        page.serverFails()
        runCurrent()

        // The rollback has run: the shared cache has the old entry back.
        assertEquals(page.shown, page.cache.get(page.key))
        assertEquals(5f, page.vm.currentRating.value)
        assertEquals(next, page.vm.archiveDetail.value)
        assertEquals(emptyList<Exception>(), errors)
    }

    @Test
    fun submitRating_ofTheRatingAlreadyShown_writesNothing() = ratingTest { page ->
        page.vm.submitRating(2f)
        runCurrent()

        assertEquals(0, page.writes.get())
        assertEquals(page.shown, page.cache.get(page.key))
    }
}
