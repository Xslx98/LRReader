package com.lanraragi.reader.ui.scene.gallery.detail

import androidx.collection.LruCache
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.reading.ReadingProgressTracker
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.domain.ArchiveDetail
import com.lanraragi.reader.module.IDataModule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import com.lanraragi.reader.domain.FavoriteState
import com.lanraragi.reader.archive.ArchiveRatingWriter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull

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
    fun getEffectiveArchive_preservesServerProfileIdFromNavArg() {
        // The detail VM resolves the source server URL from this id; if
        // the navigation argument's serverProfileId were dropped, every
        // cross-server detail fetch would be routed to the active profile
        // and 400 on archives that live elsewhere.
        val vm = GalleryDetailViewModel()
        val navArchive = archive("xprof").copy(serverProfileId = 42L)
        vm.setArchive(navArchive)

        assertEquals(42L, vm.getEffectiveArchive()?.serverProfileId)
    }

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

    @Test
    fun submitRating_optimisticallyUpdatesCurrentAndArchiveDetail() {
        val vm = GalleryDetailViewModel()
        vm.setArchiveDetail(archiveDetail("rateTok").copy(
            archive = archive("rateTok").copy(rating = 2f)
        ))
        assertEquals(2f, vm.currentRating.value)
        assertEquals(2f, vm.archiveDetail.value?.archive?.rating)

        // No ServiceRegistry in this unit test, so the network coroutine
        // will throw immediately — but optimistic writes should already
        // have hit the StateFlows synchronously before the launch
        // suspends. Verify the synchronous portion.
        try { vm.submitRating(4f) } catch (_: Throwable) { /* network path fails; OK */ }
        assertEquals(4f, vm.currentRating.value)
        assertEquals(4f, vm.archiveDetail.value?.archive?.rating)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun aRatingFailureWhileTheViewIsGone_waitsForTheNextView() = runBlocking {
        Dispatchers.setMain(Dispatchers.Unconfined)
        try {
            ServiceRegistry.initializeForTest(coroutine = null, data = detailCacheOnly(LruCache(4)))
            val vm = GalleryDetailViewModel()
            vm.ratingWriter = ArchiveRatingWriter(
                scope = CoroutineScope(Dispatchers.Unconfined),
                connections = { throw java.io.IOException("offline (test)") },
            )
            vm.setArchiveDetail(archiveDetail("rateTok").copy(archive = archive("rateTok").copy(rating = 2f)))

            // No collector: the detail view is gone while the PUT fails.
            vm.submitRating(4f)

            assertEquals(2f, vm.currentRating.value)
            val error = withTimeout(2_000) { vm.ratingError.first() }
            assertEquals("offline (test)", error.message)
            assertNull(withTimeoutOrNull(200) { vm.ratingError.first() })
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun submitRating_zeroIsTreatedAsClearRating() {
        val vm = GalleryDetailViewModel()
        vm.setArchiveDetail(archiveDetail("rateTok").copy(
            archive = archive("rateTok").copy(rating = 3f)
        ))
        try { vm.submitRating(0f) } catch (_: Throwable) { /* OK */ }
        assertEquals(0f, vm.currentRating.value)
        assertEquals(0f, vm.archiveDetail.value?.archive?.rating)
    }

    @Test
    fun submitRating_isNoOpWhenSameValue() {
        val vm = GalleryDetailViewModel()
        vm.setArchiveDetail(archiveDetail("rateTok").copy(
            archive = archive("rateTok").copy(rating = 4f)
        ))
        // currentRating already 4. Submitting 4 should not even touch
        // archiveDetail (avoids re-emitting StateFlow with same value
        // and a redundant PUT).
        val before = vm.archiveDetail.value
        try { vm.submitRating(4f) } catch (_: Throwable) { /* OK */ }
        assertEquals(4f, vm.currentRating.value)
        // Reference equality: no copy was made.
        assertEquals(true, before === vm.archiveDetail.value)
    }

    /**
     * Regression: constructing the VM must not eagerly start [GalleryDetailViewModel.localReadingPage]
     * — that flow lazily reads SharedPreferences via ServiceRegistry, which is uninitialized
     * in unit tests and would surface as kotlinx.coroutines.test's
     * `UncaughtExceptionsBeforeTest` against an unrelated test class.
     *
     * See commit history for the original eager `SharingStarted.Eagerly` flake.
     */
    @Test
    fun construction_doesNotTriggerServiceRegistry() {
        val vm = GalleryDetailViewModel()
        // StateFlow exists, holds the sentinel, and was created without throwing.
        assertNotNull(vm.localReadingPage)
        assertEquals(ReadingProgressTracker.NO_LOCAL_PROGRESS, vm.localReadingPage.value)
    }
}
