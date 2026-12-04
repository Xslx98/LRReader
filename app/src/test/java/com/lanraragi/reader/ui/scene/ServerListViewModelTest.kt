package com.lanraragi.reader.ui.scene

import com.lanraragi.reader.stubAppModule
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.awaitViewModelIdle
import com.lanraragi.reader.collectInto
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.ArchiveLocalState
import com.lanraragi.reader.dao.DailyReadingAggregate
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.dao.MiscRoomDao
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.ProfileRepository
import com.lanraragi.reader.dao.SearchHistoryRepository
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.module.IClientModule
import com.lanraragi.reader.module.IDataModule
import com.lanraragi.reader.module.Cacheable
import com.lanraragi.reader.ProfilePurgeRegistrations
import com.lanraragi.reader.reading.ReaderPageCache
import coil3.ImageLoader
import java.util.concurrent.atomic.AtomicInteger
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.containedTestScope
import com.lanraragi.reader.server.ProfileLookupCache
import com.lanraragi.reader.server.SecureCredentialStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.TimeUnit
import com.lanraragi.reader.reading.ArchiveProgressOutbox
import com.lanraragi.reader.reading.LocalReadingProgress
import com.lanraragi.reader.server.ServerCapabilityCache

/**
 * Unit tests for [ServerListViewModel].
 *
 * Uses Robolectric + in-memory Room database + MockWebServer to exercise
 * profile CRUD, activation, and connection verification.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class ServerListViewModelTest {

    private lateinit var db: AppDatabase
    private lateinit var ctx: Context
    private lateinit var server: MockWebServer
    private lateinit var eventScope: CoroutineScope
    private lateinit var cacheScope: CoroutineScope
    private lateinit var cache: ProfileLookupCache
    private val coverCacheClears = AtomicInteger()

    /** Every view model a test made, so tearDown can let their work finish first. */
    private val viewModels = mutableListOf<ServerListViewModel>()

    private fun newVm(): ServerListViewModel = ServerListViewModel().also { viewModels += it }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())

        ctx = ApplicationProvider.getApplicationContext()
        server = MockWebServer()
        server.start()

        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()

        SecureCredentialStore.initialize(ctx)
        SecureCredentialStore.initializeForTesting(
            ctx.getSharedPreferences("server_vm_test", Context.MODE_PRIVATE)
        )

        val client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()

        val testNetworkModule = stubNetworkModule(client, File(ctx.cacheDir, "test-cache"))

        val testAppModule = stubAppModule(ctx)

        cacheScope = containedTestScope()
        cache = ProfileLookupCache(ProfileRepository(db.miscDao()), cacheScope)
        val testDataModule = object : IDataModule {
            override val searchHistoryRepository get() = SearchHistoryRepository(db.browsingDao(), db)
            override val profileRepository get() = ProfileRepository(db.miscDao())
            override val profileLookupCache get() = cache
            override val historyRepository get() = HistoryRepository(db.archiveLocalStateDao(), db)
            override val quickSearchRepository get() = throw UnsupportedOperationException("not needed")
            override val favoritesRepository get() = throw UnsupportedOperationException("not needed")
            override val downloadDbRepository get() = throw UnsupportedOperationException("not needed")
            override val downloadManager get() = throw UnsupportedOperationException("not needed")
            override val favouriteStatusRouter get() = throw UnsupportedOperationException("not needed")
            override val archiveDetailCache get() = throw UnsupportedOperationException("not needed")
            override fun clearArchiveDetailCache() {}
        }

        ServiceRegistry.initializeForTest(
            network = testNetworkModule,
            client = object : IClientModule {
                override val coverImageLoader: ImageLoader get() = throw UnsupportedOperationException("not needed")
                override fun clearMemoryCache() {}
                override fun clearCoverCaches() { coverCacheClears.incrementAndGet() }
            },
            app = testAppModule,
            data = testDataModule
        )
        // The production list of what a delete clears (audit SEC-16, C22).
        ProfilePurgeRegistrations.registerAll(ctx)

        eventScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    }

    @After
    fun tearDown() {
        // A test may assert on an early step of a cascade (deleteProfile) and
        // return while the rest still runs. Its Main-thread resume would then
        // race resetMain below, which fails this test and the next one's setMain.
        viewModels.forEach { awaitViewModelIdle(it) }
        eventScope.cancel()
        cacheScope.cancel()
        Dispatchers.resetMain()
        SecureCredentialStore.clear()
        db.close()
        server.shutdown()
    }

    private fun insertProfile(name: String, url: String, isActive: Boolean = false): Long {
        return runBlocking { db.miscDao().insertServerProfile(ServerProfile(name = name, url = url, isActive = isActive)) }
    }

    /** An active profile at [url] with [key], once the cache shows it as the active server. */
    private fun activeServer(url: String, key: String, name: String = "Prior"): Long {
        val id = insertProfile(name, url, isActive = true)
        ServerSession.setApiKeyForProfile(id, key)
        awaitUntil { ServerSession.getServerUrl() == url }
        return id
    }

    /**
     * An [IDataModule] exposing [repo] as its profileRepository and throwing
     * for every other member, for tests that force a persistence failure.
     */
    private fun throwingDataModule(repo: ProfileRepository): IDataModule = object : IDataModule {
        override val searchHistoryRepository get() = SearchHistoryRepository(db.browsingDao(), db)
        override val profileRepository get() = repo
        override val profileLookupCache get() = cache
        override val historyRepository get() = HistoryRepository(db.archiveLocalStateDao(), db)
        override val quickSearchRepository get() = throw UnsupportedOperationException("not needed")
        override val favoritesRepository get() = throw UnsupportedOperationException("not needed")
        override val downloadDbRepository get() = throw UnsupportedOperationException("not needed")
        override val downloadManager get() = throw UnsupportedOperationException("not needed")
        override val favouriteStatusRouter get() = throw UnsupportedOperationException("not needed")
        override val archiveDetailCache get() = throw UnsupportedOperationException("not needed")
        override fun clearArchiveDetailCache() {}
    }

    // ── NET-7: connection tests must not touch global active auth ──

    @Test
    fun testAndAddProfile_failure_leavesGlobalAuthUntouched() {
        activeServer("http://prior.example.com:3000", "prior-key")
        // 401 = permanent failure, no retry.
        server.enqueue(MockResponse().setResponseCode(401).setBody("Unauthorized"))

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)
        // Explicit http:// scheme → single probe, no https ladder.
        vm.testAndAddProfile("X", server.url("").toString().removeSuffix("/"), "candidate-key", true)

        awaitUntil {
            events.any { it is ServerListViewModel.ServerListUiEvent.AddConnectionFailed }
        }
        assertEquals("http://prior.example.com:3000", ServerSession.getServerUrl())
        assertEquals("prior-key", ServerSession.getApiKey())
    }

    @Test
    fun testAndAddProfile_success_makesTheNewProfileTheSoleActiveOneAndSwitchesAuth() {
        val oldId = insertProfile("Old", "https://old.example.com", isActive = true)
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"name":"New","version":"0.9.8","archives_per_page":100}""")
        )

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)
        val url = server.url("").toString().removeSuffix("/")
        vm.testAndAddProfile("New", url, "new-key", allowCleartext = false)

        awaitUntil {
            events.any { it is ServerListViewModel.ServerListUiEvent.ProfileAdded }
        }
        val rows = runBlocking { db.miscDao().getAllServerProfiles() }
        val added = rows.single { it.id != oldId }
        assertEquals("exactly one active profile", listOf(added.id), rows.filter { it.isActive }.map { it.id })
        assertEquals(added.id, ServerSession.getActiveProfileId())
        assertEquals(url, ServerSession.getServerUrl())
        assertEquals("new-key", ServerSession.getApiKey())
    }

    @Test
    fun testAndAddProfile_resolvesHttpOnLan_persistsOnlyTheUserConsent() {
        // Audit C27 (ruling R11): the persisted flag is the user's consent,
        // not the resolved scheme. A LAN HTTP profile added without ticking
        // the box stays usable because the interceptor admits LAN hosts
        // (LRRCleartextRejectionInterceptorTest / InterceptorProfilePathTest).
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"name":"Mock","version":"0.9.8","archives_per_page":100}""")
        )

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)
        val url = server.url("").toString().removeSuffix("/") // http://127.0.0.1:port (LAN)
        vm.testAndAddProfile("Mock", url, "k", allowCleartext = false)

        awaitUntil {
            events.any { it is ServerListViewModel.ServerListUiEvent.ProfileAdded }
        }

        val saved = runBlocking { db.miscDao().getAllServerProfiles() }.first { it.url == url }
        assertFalse("no consent given, none may be recorded", saved.allowCleartext)
    }

    @Test
    fun testAndAddProfile_roomInsertFails_emitsFailureAndLeavesGlobalAuthUntouched() {
        // A Room insert failure after a successful probe must surface
        // AddConnectionFailed (not silently soft-lock the dialog) and must not
        // have switched the live global auth to the new server.
        activeServer("https://old.example.com", "old-key")
        server.enqueue(MockResponse().setResponseCode(200)
            .setBody("""{"name":"New","version":"0.9.8","archives_per_page":100}"""))

        val throwingDao = object : MiscRoomDao by db.miscDao() {
            override suspend fun insertActive(profile: ServerProfile, beforeCommit: (Long) -> Unit): Long {
                throw IllegalStateException("simulated Room insert failure")
            }
        }
        ServiceRegistry.initializeForTest(
            data = throwingDataModule(ProfileRepository(throwingDao))
        )

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)
        val newUrl = server.url("").toString().removeSuffix("/")
        vm.testAndAddProfile("New", newUrl, "new-key", allowCleartext = true)

        awaitUntil {
            events.any { it is ServerListViewModel.ServerListUiEvent.AddConnectionFailed }
        }
        assertEquals("global URL must stay on the old server", "https://old.example.com", ServerSession.getServerUrl())
        assertEquals("old-key", ServerSession.getApiKey())
    }

    @Test
    fun testAndAddProfile_keystoreUnavailable_rollsBackTheRowAndKeepsTheOldActive() {
        val oldId = insertProfile("Old", "https://old.example.com", isActive = true)
        server.enqueue(MockResponse().setResponseCode(200)
            .setBody("""{"name":"New Server","version":"0.9.8","archives_per_page":100}"""))
        SecureCredentialStore.simulateStorageUnavailableForTesting()

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)
        vm.testAndAddProfile("New", server.url("").toString().removeSuffix("/"), "new-key", true)

        awaitUntil {
            events.any { it is ServerListViewModel.ServerListUiEvent.SecureStorageError }
        }
        val rows = runBlocking { db.miscDao().getAllServerProfiles() }
        assertEquals("the keyless new row is rolled back", listOf(oldId), rows.map { it.id })
        assertTrue("the old profile stays active", rows.single().isActive)

        SecureCredentialStore.initializeForTesting(
            ctx.getSharedPreferences("server_vm_test_restore_add", Context.MODE_PRIVATE)
        )
    }

    @Test
    fun testAndSaveEditedProfile_keystoreUnavailable_leavesRoomUnchanged() {
        // The connection test succeeds (the probe carries the key explicitly and
        // never touches the keystore), but committing the edit must not mutate
        // Room before the fragile secure-storage write is known to succeed.
        val id = insertProfile("Old Name", "https://old.example.com", isActive = true)
        val profile = ServerProfile(id = id, name = "Old Name", url = "https://old.example.com", isActive = true)
        server.enqueue(MockResponse().setResponseCode(200)
            .setBody("""{"name":"New Server","version":"0.9.8","archives_per_page":100}"""))
        SecureCredentialStore.simulateStorageUnavailableForTesting()

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)
        val newUrl = server.url("").toString().removeSuffix("/")
        vm.testAndSaveEditedProfile(profile, 0, "New Name", newUrl, "new-key", allowCleartext = true)

        awaitUntil {
            events.any { it is ServerListViewModel.ServerListUiEvent.SecureStorageError }
        }

        val fromDb = runBlocking { db.miscDao().getAllServerProfiles() }.first { it.id == id }
        assertEquals("edit must abort before the Room write", "https://old.example.com", fromDb.url)
        assertEquals("Old Name", fromDb.name)

        // Restore secure storage for tearDown / suite order.
        SecureCredentialStore.initializeForTesting(
            ctx.getSharedPreferences("server_vm_test_restore2", Context.MODE_PRIVATE)
        )
    }

    @Test
    fun testAndSaveEditedProfile_roomWriteFails_emitsErrorInsteadOfSilentSoftLock() {
        // Keystore writes and the connection test succeed, but the Room update
        // then fails. The outer catch must surface an error event so the edit
        // dialog re-enables instead of soft-locking silently with the Save
        // button stuck disabled.
        val id = insertProfile("Old Name", "https://old.example.com", isActive = true)
        val profile = ServerProfile(id = id, name = "Old Name", url = "https://old.example.com", isActive = true)
        server.enqueue(MockResponse().setResponseCode(200)
            .setBody("""{"name":"New Server","version":"0.9.8","archives_per_page":100}"""))

        // A profile repository whose update throws, to force the post-keystore
        // persistence failure. Delegation forwards every other DAO call to the
        // real in-memory database.
        val throwingDao = object : MiscRoomDao by db.miscDao() {
            override suspend fun updateWithKey(profile: ServerProfile, beforeCommit: (Long) -> Unit) {
                throw IllegalStateException("simulated Room write failure")
            }
        }
        ServiceRegistry.initializeForTest(
            data = throwingDataModule(ProfileRepository(throwingDao))
        )

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)
        val newUrl = server.url("").toString().removeSuffix("/")
        vm.testAndSaveEditedProfile(profile, 0, "New Name", newUrl, "new-key", allowCleartext = true)

        awaitUntil {
            events.any { it is ServerListViewModel.ServerListUiEvent.EditConnectionFailed }
        }
    }

    @Test
    fun testAndSaveEditedProfile_roomWriteFails_leavesGlobalAuthUntouched() {
        // The live global auth must switch only AFTER the durable Room write
        // commits. If the Room update fails, the active server URL/key must
        // still point at the old server — otherwise traffic silently follows
        // the edited URL while the profile list shows the old one.
        val id = activeServer("https://old.example.com", "old-key", name = "Old Name")
        val profile = ServerProfile(id = id, name = "Old Name", url = "https://old.example.com", isActive = true)
        server.enqueue(MockResponse().setResponseCode(200)
            .setBody("""{"name":"New Server","version":"0.9.8","archives_per_page":100}"""))

        val throwingDao = object : MiscRoomDao by db.miscDao() {
            override suspend fun updateWithKey(profile: ServerProfile, beforeCommit: (Long) -> Unit) {
                throw IllegalStateException("simulated Room write failure")
            }
        }
        ServiceRegistry.initializeForTest(
            data = throwingDataModule(ProfileRepository(throwingDao))
        )

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)
        val newUrl = server.url("").toString().removeSuffix("/")
        vm.testAndSaveEditedProfile(profile, 0, "New Name", newUrl, "new-key", allowCleartext = true)

        awaitUntil {
            events.any { it is ServerListViewModel.ServerListUiEvent.EditConnectionFailed }
        }
        assertEquals("global URL must stay on the old server", "https://old.example.com", ServerSession.getServerUrl())
        assertEquals("old-key", ServerSession.getApiKey())
    }

    @Test
    fun testAndSaveEditedProfile_resolvesHttp_persistsCleartextAllowedFromResolvedScheme() {
        // Editing to a plain-HTTP URL (with the user's cleartext consent) must
        // persist allowCleartext = true so LRRCleartextRejectionInterceptor
        // keeps the profile usable — the saved flag tracks the resolved scheme,
        // not the stale stored flag. The stored profile starts allowCleartext =
        // false to prove the edit does not simply carry it over.
        val id = insertProfile("Old", "https://old.example.com", isActive = true)
        val profile = ServerProfile(
            id = id, name = "Old", url = "https://old.example.com",
            isActive = true, allowCleartext = false
        )
        server.enqueue(
            MockResponse().setResponseCode(200)
                .setBody("""{"name":"Mock","version":"0.9.8","archives_per_page":100}""")
        )

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)
        val newUrl = server.url("").toString().removeSuffix("/") // explicit http LAN, no fallback
        vm.testAndSaveEditedProfile(profile, 0, "New", newUrl, "k", allowCleartext = true)

        awaitUntil {
            events.any { it is ServerListViewModel.ServerListUiEvent.EditSaved }
        }

        val saved = runBlocking { db.miscDao().getAllServerProfiles() }.first { it.id == id }
        assertTrue("HTTP-resolved edit must persist allowCleartext=true", saved.allowCleartext)
        assertEquals(newUrl, saved.url)
    }

    // ── loadProfiles ───────────────────────────────────────────────

    @Test
    fun loadProfiles_activeFirst() {
        insertProfile("Inactive", "https://inactive.com", isActive = false)
        insertProfile("Active", "https://active.com", isActive = true)

        val vm = newVm()
        vm.loadProfiles()

        awaitUntil { vm.state.value.items.size == 2 }
        assertTrue("First profile should be active", vm.state.value.items[0].isActive)
        assertFalse("Second profile should be inactive", vm.state.value.items[1].isActive)
        assertEquals("Active", vm.state.value.items[0].name)
    }

    // ── activateProfile ────────────────────────────────────────────

    /**
     * A switch clears the registry's caches but keeps covers and reader pages
     * on disk: their keys name the server (cover URL) or the content (arcid),
     * so wiping them would only download them again. A delete wipes them.
     */
    @Test
    fun activateProfile_keepsTheCoverAndPageDiskCaches() {
        insertProfile("A", "https://a.com", isActive = true)
        val idB = insertProfile("B", "https://b.com")
        val page = cachedPage()
        val switchCleared = AtomicInteger()
        ServiceRegistry.registerCacheable(object : Cacheable {
            override fun clearCache() { switchCleared.incrementAndGet() }
        })

        newVm().activateProfile(ServerProfile(id = idB, name = "B", url = "https://b.com"))

        awaitUntil { switchCleared.get() == 1 }
        assertEquals(0, coverCacheClears.get())
        assertTrue(page.exists())
    }

    @Test
    fun deleteProfile_wipesTheCoverAndPageDiskCaches() {
        val gone = insertProfile("Gone", "https://gone.example")
        val page = cachedPage()

        newVm().deleteProfile(ServerProfile(id = gone, name = "Gone", url = "https://gone.example"))

        awaitUntil { coverCacheClears.get() == 1 && !page.exists() }
    }

    private fun cachedPage(): java.io.File =
        ReaderPageCache.getCacheFile(ctx, "arc", 0).also {
            it.parentFile!!.mkdirs()
            it.writeBytes(ByteArray(16))
        }

    @Test
    fun activateProfile_deactivatesOthersAndActivatesTarget() {
        val id1 = insertProfile("A", "https://a.com", isActive = true)
        val id2 = insertProfile("B", "https://b.com", isActive = false)
        val profileB = ServerProfile(id = id2, name = "B", url = "https://b.com", isActive = false)

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)

        vm.activateProfile(profileB)

        awaitUntil { events.any { it is ServerListViewModel.ServerListUiEvent.ProfileActivated } }

        val allProfiles = runBlocking { db.miscDao().getAllServerProfiles() }
        val profileAFromDb = allProfiles.find { it.id == id1 }
        val profileBFromDb = allProfiles.find { it.id == id2 }

        assertFalse("Profile A should be deactivated", profileAFromDb!!.isActive)
        assertTrue("Profile B should be activated", profileBFromDb!!.isActive)

        val activated = events.filterIsInstance<ServerListViewModel.ServerListUiEvent.ProfileActivated>().first()
        assertEquals("B", activated.profile.name)
    }

    @Test
    fun activateProfile_pointsTheAuthSessionAtTheProfileBeforeReporting() {
        insertProfile("A", "https://a.com", isActive = true)
        val id2 = insertProfile("B", "https://b.com", isActive = false)
        ServerSession.setApiKeyForProfile(id2, "key-b")
        val profileB = ServerProfile(id = id2, name = "B", url = "https://b.com", isActive = false)
        val versionBefore = ServerSession.serverConfigVersion

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)
        vm.activateProfile(profileB)
        awaitUntil { events.any { it is ServerListViewModel.ServerListUiEvent.ProfileActivated } }

        // Done by the view model (off main) by the time the Scene hears of it.
        assertEquals("https://b.com", ServerSession.getServerUrl())
        assertEquals("key-b", ServerSession.getApiKey())
        assertEquals("B", ServerSession.activeServer()?.name)
        assertEquals(id2, ServerSession.getActiveProfileId())
        assertTrue(ServerSession.serverConfigVersion > versionBefore)
    }

    @Test
    fun activateProfile_withNoCollector_clearsCachesAndKeepsTheEventForTheNextView() {
        insertProfile("A", "https://a.com", isActive = true)
        val id2 = insertProfile("B", "https://b.com", isActive = false)
        val profileB = ServerProfile(id = id2, name = "B", url = "https://b.com", isActive = false)
        val cleared = java.util.concurrent.atomic.AtomicInteger()
        ServiceRegistry.registerCacheable(object : com.lanraragi.reader.module.Cacheable {
            override fun clearCache() { cleared.incrementAndGet() }
        })

        // The scene's view is gone (Back / rotation) while the switch runs.
        val vm = newVm()
        vm.activateProfile(profileB)
        awaitViewModelIdle(vm)

        // The previous server's caches go even though no scene heard of it.
        awaitUntil { cleared.get() == 1 }
        // The re-attached view still gets the result exactly once.
        val events = vm.uiEvent.collectInto(eventScope)
        awaitUntil { events.any { it is ServerListViewModel.ServerListUiEvent.ProfileActivated } }
        assertEquals(1, events.size)
    }

    // ── deleteProfile ──────────────────────────────────────────────

    @Test
    fun deleteProfile_cascadesSearchHistory() {
        val id = insertProfile("Doomed", "https://doomed.com")
        val profile = ServerProfile(id = id, name = "Doomed", url = "https://doomed.com")
        ServerSession.setApiKeyForProfile(id, "test-key")
        val historyRepo = SearchHistoryRepository(db.browsingDao(), db)
        runBlocking { historyRepo.recordSearch(id, "doomed query") }

        val vm = newVm()
        vm.loadProfiles()
        awaitUntil { vm.state.value.items.size == 1 }

        vm.deleteProfile(profile)

        awaitUntil { runBlocking { historyRepo.recentSearches(id) }.isEmpty() }
    }

    @Test
    fun deleteProfile_reloadsProfilesAfterDeletion() {
        insertProfile("Keep", "https://keep.com")
        val id2 = insertProfile("Remove", "https://remove.com")
        val toDelete = ServerProfile(id = id2, name = "Remove", url = "https://remove.com")
        ServerSession.setApiKeyForProfile(id2, "key")

        val vm = newVm()
        vm.loadProfiles()
        awaitUntil { vm.state.value.items.size == 2 }

        vm.deleteProfile(toDelete)
        awaitUntil { vm.state.value.items.size == 1 }

        assertEquals("Keep", vm.state.value.items[0].name)
    }

    /**
     * Audit 2026-10-04 C02: deleting the active profile must leave no active
     * server and no key for the deleted server's host.
     */
    @Test
    fun deleteProfile_activeProfile_leavesNoActiveServer() {
        val id = insertProfile("Retired NAS", "http://192.168.1.50:3000", isActive = true)
        val profile = ServerProfile(
            id = id, name = "Retired NAS", url = "http://192.168.1.50:3000", isActive = true
        )
        ServerSession.setApiKeyForProfile(id, "nas-key")
        awaitUntil { ServerSession.getActiveProfileId() == id }

        val vm = newVm()
        vm.deleteProfile(profile)

        awaitUntil { ServerSession.activeServer() == null }
        assertEquals(null, ServerSession.getApiKeyForProfile(id))
        assertEquals(null, ServerSession.getApiKey())
        assertEquals(null, ServerSession.getServerUrl())
        assertEquals(0L, ServerSession.getActiveProfileId())
    }

    /**
     * Audit 2026-10-04 C22: a deleted profile's reading history, local
     * favourites and stats aggregates are purged; its download rows and other
     * profiles' data stay.
     */
    @Test
    fun deleteProfile_purgesReadingStateButKeepsDownloads() {
        val gone = insertProfile("Gone", "https://gone.example")
        val kept = insertProfile("Kept", "https://kept.example")
        ServerSession.setApiKeyForProfile(gone, "k")
        val dao = db.archiveLocalStateDao()
        val stats = db.statsDao()
        runBlocking {
            dao.upsert(ArchiveLocalState(arcid = "read", serverProfileId = gone, archiveJson = "{}", historyTime = 1L))
            dao.upsert(ArchiveLocalState(arcid = "fav", serverProfileId = gone, archiveJson = "{}", favoriteTime = 1L))
            dao.upsert(
                ArchiveLocalState(
                    arcid = "dl", serverProfileId = gone, archiveJson = "{}",
                    downloadState = DownloadState.FINISH, downloadTime = 1L, historyTime = 1L,
                )
            )
            dao.upsert(ArchiveLocalState(arcid = "other", serverProfileId = kept, archiveJson = "{}", historyTime = 1L))
            stats.insertDailyAggregateIfAbsent(DailyReadingAggregate(epochDay = 1, serverProfileId = gone, pagesRead = 5))
            stats.insertDailyAggregateIfAbsent(DailyReadingAggregate(epochDay = 1, serverProfileId = kept, pagesRead = 7))
        }

        val vm = newVm()
        vm.deleteProfile(ServerProfile(id = gone, name = "Gone", url = "https://gone.example"))

        awaitUntil { runBlocking { stats.getDailyAggregatesForProfile(gone) }.isEmpty() }
        runBlocking {
            assertEquals(null, dao.loadByArcidAndProfile("read", gone))
            assertEquals(null, dao.loadByArcidAndProfile("fav", gone))
            val download = dao.loadByArcidAndProfile("dl", gone)
            assertEquals(DownloadState.FINISH, download?.downloadState)
            assertEquals(null, download?.historyTime)
            assertTrue(dao.loadByArcidAndProfile("other", kept)?.historyTime != null)
            assertEquals(1, stats.getDailyAggregatesForProfile(kept).size)
        }
    }

    @Test
    fun deleteProfile_inactiveProfile_keepsActiveSession() {
        val activeId = activeServer("http://192.168.1.10:3000", "home-key", name = "Home")
        val otherId = insertProfile("Other", "https://other.example")

        val vm = newVm()
        vm.deleteProfile(ServerProfile(id = otherId, name = "Other", url = "https://other.example"))

        awaitUntil { runBlocking { db.miscDao().getAllServerProfiles() }.size == 1 }
        assertEquals("home-key", ServerSession.getApiKey())
        assertEquals(activeId, ServerSession.getActiveProfileId())
    }

    @Test
    fun deleteProfile_secureStorageUnavailable_emitsSecureStorageError() {
        val id = insertProfile("Test", "https://test.com")
        val profile = ServerProfile(id = id, name = "Test", url = "https://test.com")

        SecureCredentialStore.simulateStorageUnavailableForTesting()

        val vm = newVm()
        val events = vm.uiEvent.collectInto(eventScope)

        vm.deleteProfile(profile)

        awaitUntil { events.isNotEmpty() }
        assertTrue("Should emit SecureStorageError",
            events.any { it is ServerListViewModel.ServerListUiEvent.SecureStorageError })

        // Profile should NOT be deleted
        val remaining = runBlocking { db.miscDao().getAllServerProfiles() }
        assertEquals("Profile should still exist", 1, remaining.size)

        // Restore secure storage for tearDown
        SecureCredentialStore.initializeForTesting(
            ctx.getSharedPreferences("server_vm_test_restore", Context.MODE_PRIVATE)
        )
    }

    /** Audit SEC-16: per-server state outside Room goes with the profile. */
    @Test
    fun deleteProfile_dropsTheServersCapabilityFactsAndPendingProgress() {
        val gone = insertProfile("Gone", "https://gone.example/")
        val outboxPrefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("outbox_sec16_test", Context.MODE_PRIVATE)
        outboxPrefs.edit().clear().commit()
        ArchiveProgressOutbox.installForTesting(outboxPrefs)
        try {
            ServerCapabilityCache.setTracksProgress("https://gone.example", true)
            ServerCapabilityCache.setTracksProgress("https://kept.example", true)
            ArchiveProgressOutbox.markPending("https://gone.example", "arc", 3)
            ArchiveProgressOutbox.markPending("https://kept.example", "arc", 5)

            newVm().deleteProfile(ServerProfile(id = gone, name = "Gone", url = "https://gone.example/"))

            awaitUntil { ArchiveProgressOutbox.entries().none { it.baseUrl == "https://gone.example" } }
            assertEquals(listOf("https://kept.example"), ArchiveProgressOutbox.entries().map { it.baseUrl })
            assertEquals(null, ServerCapabilityCache.tracksProgress("https://gone.example"))
            assertEquals(true, ServerCapabilityCache.tracksProgress("https://kept.example"))
        } finally {
            ArchiveProgressOutbox.installForTesting(null)
            ServerCapabilityCache.clear()
        }
    }

    @Test
    fun deleteProfile_dropsTheProfilesKeptChapters() {
        // The cascade's earlier tank-cover step reads Settings.
        com.lanraragi.reader.Settings.initialize(ctx)
        val gone = insertProfile("Gone", "https://gone.example")
        val kept = insertProfile("Kept", "https://kept.example")
        val store = com.lanraragi.reader.reading.ChapterStore.of(ctx)
        val toc = listOf(com.lanraragi.reader.client.api.data.LRRTocEntry(1, "One"))
        store.update(gone, "arc", toc)
        store.update(kept, "arc", toc)

        newVm().deleteProfile(ServerProfile(id = gone, name = "Gone", url = "https://gone.example"))

        awaitUntil { store.read(gone, "arc").isEmpty() }
        assertEquals(toc, store.read(kept, "arc"))
    }

    /** Audit 2026-10-06 C37: the deleted profile's `<id>:*` local reading positions go with it. */
    @Test
    fun deleteProfile_dropsTheProfilesLocalReadingProgress() {
        // The cascade's earlier tank-cover step reads Settings.
        com.lanraragi.reader.Settings.initialize(ctx)
        val gone = insertProfile("Gone", "https://gone.example")
        val kept = insertProfile("Kept", "https://kept.example")
        val prefs = LocalReadingProgress.prefs(ctx)
        prefs.edit().clear().commit()
        LocalReadingProgress.resetForTest()
        try {
            LocalReadingProgress.profileId = { gone }
            LocalReadingProgress.save(ctx, "arc", 5, nowSeconds = 100)
            LocalReadingProgress.profileId = { kept }
            LocalReadingProgress.save(ctx, "arc", 9, nowSeconds = 200)

            newVm().deleteProfile(ServerProfile(id = gone, name = "Gone", url = "https://gone.example"))

            awaitUntil { prefs.all.keys.none { it.startsWith("$gone:") } }
            assertEquals(
                setOf(LocalReadingProgress.key(kept, "arc"), LocalReadingProgress.key(kept, "arc") + "_ts"),
                prefs.all.keys,
            )
        } finally {
            LocalReadingProgress.resetForTest()
            prefs.edit().clear().commit()
        }
    }
}
