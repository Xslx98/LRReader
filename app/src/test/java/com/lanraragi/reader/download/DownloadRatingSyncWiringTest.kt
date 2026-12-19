package com.lanraragi.reader.download

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.installProfiles
import com.lanraragi.reader.stubNetworkModule
import kotlinx.coroutines.runBlocking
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
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList

/**
 * The rating sync a [DownloadManager] runs after it loaded its downloads
 * (audit 2026-12-18 L-G6): each download takes its rating from the server it
 * came from, at most once a day per server. How the ratings are fetched is
 * DownloadRatingSyncTest's subject; this is the manager's side of it.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class DownloadRatingSyncWiringTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var fixture: DownloadEngineFixture
    private val server = MockWebServer()

    /** Request paths in arrival order, e.g. "/fresh/api/search". */
    private val requests = CopyOnWriteArrayList<String>()

    /** Tags the search listing of each server ("stale", "fresh", "never") gives its one archive. */
    private val serverTags = mapOf("stale" to "rating:⭐⭐", "fresh" to "rating:⭐⭐⭐⭐⭐", "never" to "artist:x, rating:⭐⭐⭐⭐")

    private val prefs get() = context.getSharedPreferences("download_rating_sync", Context.MODE_PRIVATE)

    // Listeners are held weakly by the manager.
    private val changes = CopyOnWriteArrayList<String>()
    private val listener = object : DownloadInfoListener {
        override fun onChange() {
            changes += "change"
        }

        override fun onRenameLabel(from: String, to: String) = throw UnsupportedOperationException()
        override fun onUpdateLabels() = throw UnsupportedOperationException()
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        prefs.edit { clear() }
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.requestUrl!!.encodedPath
                requests += path
                val name = path.trim('/').substringBefore('/')
                return when {
                    path.endsWith("/api/info") -> MockResponse().setBody("{}")
                    path.endsWith("/api/search") -> MockResponse().setBody(
                        """{"data":[{"arcid":"${arcid(name)}","title":"T","tags":"${serverTags.getValue(name)}",""" +
                            """"isnew":"false","extension":"zip","filename":"f.zip","pagecount":10,""" +
                            """"progress":0,"lastreadtime":0}],"draw":1,"recordsFiltered":1,"recordsTotal":1}"""
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()
        fixture = DownloadEngineFixture(context, SteeredWorkerEnv(tmp.root))
    }

    @After
    fun tearDown() {
        fixture.close()
        server.shutdown()
        prefs.edit { clear() }
    }

    private fun arcid(name: String) = name.first().toString().repeat(40)

    private fun rowOn(profileId: Long, name: String, time: Long): DownloadInfo =
        downloadRow(arcid(name), DownloadState.FINISH, time = time).apply {
            serverProfileId = profileId
            rating = 1f
        }

    private fun storedRatings() =
        runBlocking { fixture.dbRepo.getAllDownloadInfo() }.associate { it.arcid to it.rating }

    @Test
    fun aStartedManager_takesRatingsFromEachDownloadsOwnServer_atMostOnceADayPerServer() {
        val now = System.currentTimeMillis()
        val day = 24L * 60 * 60 * 1000
        // Synced a minute less than a day ago: left alone. A minute more: due again.
        prefs.edit {
            putLong("last_1", now - day + 60_000)
            putLong("last_2", now - day - 60_000)
        }
        // Newest first, so the servers are visited in the order 1, 2, 3.
        fixture.seedRows(rowOn(1L, "fresh", time = 300L), rowOn(2L, "stale", time = 200L), rowOn(3L, "never", time = 100L))
        installProfiles(
            ServerProfile(1L, "Synced today", server.url("/fresh/").toString(), true),
            ServerProfile(2L, "Synced yesterday", server.url("/stale/").toString(), false),
            ServerProfile(3L, "Never synced", server.url("/never/").toString(), false),
        )
        ServiceRegistry.overrideForTest(network = stubNetworkModule(client = OkHttpClient()))

        // A process start: the manager loads its downloads, then syncs.
        fixture.restart()
        fixture.manager.addDownloadInfoListener(listener)

        awaitUntil(timeoutMs = 15_000, message = "the sync never reported a change; requests: $requests") {
            changes.isNotEmpty()
        }
        val live = fixture.manager.allDownloadInfoList.associate { it.arcid to it.rating }
        assertEquals(mapOf(arcid("fresh") to 1f, arcid("stale") to 2f, arcid("never") to 4f), live)
        assertEquals("Room holds what the list shows", live, storedRatings())
        assertEquals("one change for the whole sync", listOf("change"), changes)
        assertTrue("the server synced today was not asked at all: $requests", requests.none { it.startsWith("/fresh/") })
        assertEquals(
            listOf("/stale/api/info", "/stale/api/search", "/never/api/info", "/never/api/search"),
            requests.toList(),
        )
        // Each synced server is stamped, so the next start within a day leaves it alone.
        assertEquals(now - day + 60_000, prefs.getLong("last_1", 0L))
        assertTrue(prefs.getLong("last_2", 0L) >= now)
        assertTrue(prefs.getLong("last_3", 0L) >= now)

        requests.clear()
        fixture.restart()

        // Everything is within its day now: the sync ends before any request, on this thread.
        assertTrue("a second start the same day asked a server: $requests", requests.isEmpty())
        assertEquals(live, fixture.manager.allDownloadInfoList.associate { it.arcid to it.rating })
    }
}
