package com.lanraragi.reader.ui

import android.app.Application
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.dao.ProfileRepository
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.inMemoryAppDatabase
import com.lanraragi.reader.installProfiles
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.module.INetworkModule
import com.lanraragi.reader.module.NetworkMonitor
import com.lanraragi.reader.reading.ReaderPageCache
import com.lanraragi.reader.stubDataModule
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.robolectric.shadows.ShadowNetwork

/**
 * Everything a continue-reading link reads on its way to the reader: the
 * history row and the profile in Room, whether the archive is downloaded,
 * whether there is a network, the profile's address for the page warm-up, and
 * a server at that address, which knows no archive unless [answer] says so.
 *
 * Build it in @Before (it installs the modules), [close] it in @After.
 */
class ContinueReadingFixture(
    context: Application,
    val db: AppDatabase = inMemoryAppDatabase(context),
) {
    val history = HistoryRepository(db.archiveLocalStateDao(), db)
    val profiles = ProfileRepository(db.miscDao())
    private val server = MockWebServer()

    /** The server's answer to [RecordedRequest.getPath]; null is a 404. */
    @Volatile
    var answer: (String) -> MockResponse? = { null }

    /** Set, every read of the history fails with it. */
    @Volatile
    var historyFailure: RuntimeException? = null

    private val lookup: MutableStateFlow<List<ServerProfile>>
    private val url: String

    init {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                answer(request.path.orEmpty()) ?: MockResponse().setResponseCode(404)
        }
        server.start()
        url = server.url("").toString().removeSuffix("/")
        val downloads = DownloadDbRepository(db.archiveLocalStateDao(), db.downloadDao(), db, Dispatchers.Unconfined)
        val monitor = NetworkMonitor(context).apply { handleAvailable(ShadowNetwork.newInstance(1)) }
        ServiceRegistry.initializeForTest(
            CoroutineModule(),
            network = object : INetworkModule by stubNetworkModule(OkHttpClient()) {
                override val networkMonitor = monitor
            },
            data = object : IDataModule by stubDataModule() {
                override val historyRepository: HistoryRepository get() = historyFailure?.let { throw it } ?: history
                override val profileRepository get() = profiles
                override val downloadDbRepository get() = downloads
            },
        )
        lookup = installProfiles()
    }

    /** A server profile at this fixture's server, in Room and in the process-wide lookup; returns its id. */
    fun addProfile(name: String, id: Long = 0L): Long {
        val stored = runBlocking { profiles.insert(ServerProfile(id = id, name = name, url = url, isActive = lookup.value.isEmpty())) }
        lookup.value += ServerProfile(stored, name, url, lookup.value.isEmpty(), true)
        return stored
    }

    fun close() {
        // The page warm-up an opened archive starts has ended (the server has no such archive).
        val background = ServiceRegistry.coroutineModule.ioScope.coroutineContext.job
        awaitUntil(message = "a background job never ended") { background.children.none() }
        ReaderPageCache.clearCache()
        server.shutdown()
        db.close()
    }
}
