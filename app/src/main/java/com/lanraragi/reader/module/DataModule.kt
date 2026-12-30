package com.lanraragi.reader.module

import android.content.Context
import androidx.collection.LruCache
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.domain.ArchiveDetail
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.dao.FavoritesRepository
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.dao.ProfileRepository
import com.lanraragi.reader.dao.QuickSearchRepository
import com.lanraragi.reader.dao.SearchHistoryRepository
import com.lanraragi.reader.download.DownloadManager
import com.lanraragi.reader.download.DownloadReadingHooks
import com.lanraragi.reader.reading.ReadingDownloadHooks
import com.lanraragi.reader.server.ProfileLookupCache
import com.lanraragi.reader.server.SecureCredentialStore
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import com.lanraragi.reader.domain.FavoriteState

/**
 * Manages data-layer singletons: DownloadManager, GalleryDetailCache,
 * and the repositories.
 * Extracted from LRReaderApplication to reduce its responsibility scope.
 */
class DataModule(private val context: Context) : IDataModule, Cacheable {


    override val downloadManager: DownloadManager by lazy { DownloadManager(context) }

    override val downloadReadingHooks: DownloadReadingHooks by lazy { ReadingDownloadHooks(context) }

    override val historyRepository: HistoryRepository by lazy {
        val db = AppDatabase.getInstance(context)
        HistoryRepository(db.archiveLocalStateDao(), db)
    }

    override val bookPreferences by lazy {
        com.lanraragi.reader.dao.BookPreferences(AppDatabase.getInstance(context).miscDao())
    }

    private val directions = lazy {
        com.lanraragi.reader.reading.ReadingDirections(
            AppDatabase.getInstance(context), ServiceRegistry.coroutineModule.ioScope,
            { id -> profileLookupCache.snapshot.value?.let { profileLookupCache.findById(id)?.url.orEmpty() } },
            {
                androidx.lifecycle.ProcessLifecycleOwner.get().lifecycle.currentState
                    .isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED) &&
                    context.getSystemService(android.os.PowerManager::class.java)?.isPowerSaveMode == false
            },
            com.lanraragi.reader.server.ServerSession::accountRevision,
            { id -> context.getSharedPreferences("direction_index_$id", 0) },
        )
    }

    override val readingDirections
        get() = if (com.lanraragi.reader.reading.ReadingDirections.AVAILABLE) directions.value else null

    override val profileRepository: ProfileRepository by lazy {
        ProfileRepository(AppDatabase.getInstance(context).miscDao())
    }

    override val profileLookupCache: ProfileLookupCache by lazy {
        // Off main: main-thread readers block on the first emission. An
        // install that may still hold the pre-v2.5 active-server copy waits
        // for the boot migration first, so its first launch after the
        // update does not see "no active server".
        val profiles = profileRepository.observeAll()
        ProfileLookupCache(
            profiles = if (SecureCredentialStore.mayHoldLegacyActiveSession()) {
                flow {
                    AppModule.activeProfileIdDeferred.await()
                    emitAll(profiles)
                }
            } else {
                profiles
            },
            scope = ServiceRegistry.coroutineModule.ioScope,
        )
    }

    override val quickSearchRepository: QuickSearchRepository by lazy {
        QuickSearchRepository(AppDatabase.getInstance(context).browsingDao())
    }

    override val searchHistoryRepository: SearchHistoryRepository by lazy {
        val db = AppDatabase.getInstance(context)
        SearchHistoryRepository(db.browsingDao(), db)
    }

    override val favoritesRepository: FavoritesRepository by lazy {
        val db = AppDatabase.getInstance(context)
        FavoritesRepository(db.archiveLocalStateDao(), db)
    }

    override val downloadDbRepository: DownloadDbRepository by lazy {
        val db = AppDatabase.getInstance(context)
        DownloadDbRepository(
            db.archiveLocalStateDao(),
            db.downloadDao(),
            db,
        )
    }

    override val archiveDetailCache: LruCache<String, ArchiveDetail> by lazy {
        LruCache<String, ArchiveDetail>(150)
    }

    override val archiveFavoriteCache: LruCache<String, FavoriteState> by lazy {
        LruCache<String, FavoriteState>(150)
    }

    override fun clearArchiveDetailCache() {
        archiveDetailCache.evictAll()
        archiveFavoriteCache.evictAll()
    }

    override fun clearCache() {
        if (directions.isInitialized()) directions.value.store.invalidate()
        archiveDetailCache.evictAll()
        archiveFavoriteCache.evictAll()
    }
}
