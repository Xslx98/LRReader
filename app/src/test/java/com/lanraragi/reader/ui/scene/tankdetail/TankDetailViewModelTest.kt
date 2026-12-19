package com.lanraragi.reader.ui.scene.tankdetail

import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.stubAppModule
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.event.AppEventBus
import com.lanraragi.reader.event.ArchiveDeletedEvent
import com.lanraragi.reader.collectInto
import com.lanraragi.reader.awaitViewModelIdle
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.cover.TankCoverCacheStamp
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.server.ServerCapabilityCache
import com.lanraragi.reader.server.TankoubonSupportGate
import com.lanraragi.reader.tankoubon.TankRepository
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.domain.TagGroup
import androidx.room.Room
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.download.TankMembershipSync
import com.lanraragi.reader.module.IDataModule
import kotlinx.coroutines.runBlocking
import com.lanraragi.reader.ui.scene.tankdetail.TankDetailViewModel.LoadState
import com.lanraragi.reader.ui.scene.tankdetail.TankDetailViewModel.OfflineTank
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * [TankDetailViewModel] load contract (spec 2026-09-22 §4, plan A-1):
 * `/full` → members in `archives` order, totals + page offsets, the
 * tank's OWN tags/rating, the category heart from static categories;
 * a failed fetch falls back to the downloaded-tank snapshot (offline
 * mode, editing disabled); nothing local → error; 404 → unsupported.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class TankDetailViewModelTest {

    private lateinit var server: MockWebServer
    private lateinit var ctx: Context
    private lateinit var eventScope: CoroutineScope

    @Volatile
    private var fullStatus = 200

    @Volatile
    private var categoriesStatus = 200

    @Volatile
    private var tankTags: String? = "artist:foo, rating:4, language:english"

    @Volatile
    private var putStatus = 200

    /** Body of GET /api/info; null = 404 (an unknown capability). */
    @Volatile
    private var serverInfo: String? = null

    @Volatile
    private var deleteStatus = 200

    private val deletes = AtomicInteger(0)

    /** `metadata.tags` of every PUT /api/tankoubons/{id} the mock received. */
    private val putTags = CopyOnWriteArrayList<String>()

    /** Body of every PUT /api/tankoubons/{id}, to check what else it sends. */
    private val putBodies = CopyOnWriteArrayList<String>()

    /** Status of the cover probe (HEAD /thumbnail): 202 = no generated cover yet. */
    @Volatile
    private var thumbStatus = 200

    /** When true, `full_data` holds a fourth member that `archives` does not list. */
    @Volatile
    private var extraMember = false

    @Volatile
    private var archiveCategoriesJson =
        """[{"id":"SET_STATIC","name":"Favs","archives":["$TANK"],"pinned":"0","search":""}]"""

    /** GET /api/categories requests (the full list; the heart should not need it). */
    private val fullCategoryListRequests = AtomicInteger(0)

    @Volatile
    private var archiveCategoriesStatus = 200

    @Volatile
    private var categoriesJson = """[
        {"id":"SET_STATIC","name":"Favs","archives":["$TANK"],"pinned":"0","search":""},
        {"id":"SET_DYN","name":"Dyn","archives":["$TANK"],"pinned":"0","search":"foo"}
    ]"""

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        ctx = ApplicationProvider.getApplicationContext()
        TankoubonSupportGate.clear()
        ServerCapabilityCache.clear()
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return when {
                    request.method == "PUT" && path == "/api/tankoubons/$TANK" -> {
                        val raw = request.body.readUtf8()
                        putBodies.add(raw)
                        val body = Json.parseToJsonElement(raw).jsonObject
                        putTags.add(body.getValue("metadata").jsonObject.getValue("tags").jsonPrimitive.content)
                        if (putStatus == 200) {
                            MockResponse().setBody("""{"success":1}""")
                        } else {
                            MockResponse().setResponseCode(putStatus)
                        }
                    }
                    request.method == "DELETE" && path == "/api/tankoubons/$TANK" -> {
                        deletes.incrementAndGet()
                        if (deleteStatus == 200) {
                            MockResponse().setBody("""{"success":1}""")
                        } else {
                            MockResponse().setResponseCode(deleteStatus)
                        }
                    }
                    path.startsWith("/api/info") ->
                        serverInfo?.let { MockResponse().setBody(it) } ?: MockResponse().setResponseCode(404)
                    path.startsWith("/api/tankoubons/$TANK/full") ->
                        if (fullStatus == 200) {
                            MockResponse().setBody(fullJson())
                        } else {
                            MockResponse().setResponseCode(fullStatus)
                        }
                    // HEAD (cover probes) must not carry a body, or it corrupts the connection.
                    path.startsWith("/api/tankoubons/$TANK/thumbnail") ->
                        if (request.method == "HEAD") {
                            MockResponse().setResponseCode(thumbStatus)
                        } else {
                            MockResponse().setBody("x")
                        }
                    path.startsWith("/api/archives/$TANK/categories") ->
                        if (archiveCategoriesStatus == 200) {
                            MockResponse().setBody(
                                """{"operation":"find_arc_categories","success":1,"categories":$archiveCategoriesJson}"""
                            )
                        } else {
                            MockResponse().setResponseCode(archiveCategoriesStatus)
                        }
                    path.startsWith("/api/categories") ->
                        if (categoriesStatus == 200) {
                            fullCategoryListRequests.incrementAndGet()
                            MockResponse().setBody(categoriesJson)
                        } else {
                            MockResponse().setResponseCode(categoriesStatus)
                        }
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        server.start()

        val client = OkHttpClient.Builder()
            .connectTimeout(2, TimeUnit.SECONDS)
            .readTimeout(2, TimeUnit.SECONDS)
            .build()
        SecureCredentialStore.initialize(ctx)
        SecureCredentialStore.initializeForTesting(ctx.getSharedPreferences("tank_detail_test", Context.MODE_PRIVATE))

        val testNetworkModule = stubNetworkModule(client, File(ctx.cacheDir, "test-cache"))
        val testAppModule = stubAppModule(ctx)
        ServiceRegistry.initializeForTest(network = testNetworkModule, app = testAppModule)
        // After initializeForTest, which starts from a clean registry.
        installActiveServer(server.url("").toString().removeSuffix("/"))
        eventScope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    }

    @After
    fun tearDown() {
        eventScope.cancel()
        Dispatchers.resetMain()
        SecureCredentialStore.clear()
        TankoubonSupportGate.clear()
        ServerCapabilityCache.clear()
        server.shutdown()
    }

    private fun member(id: String, title: String, pages: Int) =
        """{"arcid":"$id","title":"$title","tags":"artist:foo, rating:2","lastreadtime":0,"progress":0,""" +
            """"pagecount":$pages,"isnew":"false","extension":"zip","filename":"$id.zip","summary":""}"""

    /** full_data deliberately in a DIFFERENT order than `archives`. */
    private fun fullJson(): String {
        val tags = tankTags?.let { "\"$it\"" } ?: "null"
        return """{"result":{"id":"$TANK","name":"My Tank","summary":"s","tags":$tags,"progress":12,""" +
            """"archives":["$ID_A","$ID_B","$ID_C"],""" +
            """"full_data":[${member(ID_C, "c", 30)},${member(ID_A, "a", 10)},${member(ID_B, "b", 20)}""" +
            (if (extraMember) ",${member(ID_D, "d", 5)}" else "") + "]}," +
            """"total":1,"filtered":1}"""
    }

    private fun newVm(offline: OfflineTank? = null): TankDetailViewModel {
        val vm = TankDetailViewModel(
            baseUrlResolver = { ServerSession.getServerUrl()!! },
            offlineSource = { _, _ -> offline },
            membershipSync = { profileId, url, tanks -> membershipSyncs.add(Triple(profileId, url, tanks)) },
        )
        // Category promotion has its own wire tests (TankCategorySyncerTest); record the calls here.
        vm.tanks = TankRepository(
            { _, _, _ -> },
            deleteSteps = TankRepository.DeleteSteps(
                clearCategories = { _, _, id, name -> categoryCalls.add("dissolve $id $name deletes=${deletes.get()}"); true },
                forgetCoverChoice = { forgotten.add(it) },
                dissolveDownloadGroup = { dissolved.add(it) },
            ),
        )
        vm.resetCategoriesOp = { _, _, id, _, members -> categoryCalls.add("reset $id ${members.size}"); true }
        vm.init(TANK, "Seed Name", profileId = 0L)
        return vm
    }

    /** Every hand-over to the membership follow: profile id, server URL, what the server holds. */
    private val membershipSyncs = CopyOnWriteArrayList<Triple<Long, String, List<TankMembershipSync.TankTruth>>>()

    private val forgotten = CopyOnWriteArrayList<String>()
    private val dissolved = CopyOnWriteArrayList<String>()
    private val categoryCalls = CopyOnWriteArrayList<String>()

    private fun awaitSettled(vm: TankDetailViewModel) =
        awaitUntil { vm.loadState.value !is LoadState.Loading && vm.loadState.value !is LoadState.Idle }

    @Test
    fun load_ordersMembersByArchivesAndComputesTotals() {
        val vm = newVm()
        vm.load()
        awaitSettled(vm)

        val state = vm.state.value
        assertNotNull(state)
        state!!
        assertTrue(vm.loadState.value is LoadState.Loaded)
        assertEquals("My Tank", state.name)
        assertEquals(listOf(ID_A, ID_B, ID_C), state.members.map { it.arcid })
        assertEquals(60, state.totalPages)
        assertEquals(listOf(0, 10, 30, 60), state.pageOffsets)
        assertEquals(3, state.memberCount)
        assertEquals(12, state.progress)
        assertFalse(state.offline)
        assertEquals(0L, state.members.first().serverProfileId)
    }

    @Test
    fun load_aServerThatDoesNotTrackProgressReportsNone() {
        // Its tank progress froze when tracking was turned off: it says nothing about where anyone is.
        serverInfo = """{"name":"s","version":"0.9.50","server_tracks_progress":0}"""
        val vm = newVm()
        vm.load()
        awaitSettled(vm)

        assertEquals(0, vm.state.value!!.progress)
    }

    @Test
    fun load_exposesTankOwnTagsAndRatingNotMembers() {
        val vm = newVm()
        vm.load()
        awaitSettled(vm)

        val state = vm.state.value!!
        assertEquals("artist:foo, rating:4, language:english", state.tags)
        assertEquals(4f, state.rating, 0f)
        assertEquals(
            listOf(TagGroup("artist", listOf("foo")), TagGroup("rating", listOf("4")), TagGroup("language", listOf("english"))),
            state.tagGroups,
        )
    }

    @Test
    fun load_tagLessTankIsNeverFilledAndShowsTheMembersTagsReadOnly() {
        tankTags = null
        val vm = newVm()
        vm.load()
        awaitSettled(vm)

        // Owner ruling 2026-12-06: the tank's tags are its own; members'
        // tags are shown apart (rating excluded) and never written to it.
        val state = vm.state.value!!
        assertTrue(putTags.isEmpty())
        assertEquals("", state.tags)
        assertEquals("no rating tag = the shared -1 sentinel, as for archives", -1f, state.rating, 0f)
        assertEquals(emptyList<TagGroup>(), state.tagGroups)
        assertEquals(listOf(TagGroup("artist", listOf("foo"))), state.memberTagGroups)
    }

    @Test
    fun load_taggedTankIsNotRewrittenAndHidesMemberTagsItHolds() {
        val vm = loadedVm()

        assertTrue(putTags.isEmpty())
        assertEquals("artist:foo, rating:4, language:english", vm.state.value!!.tags)
        assertEquals(emptyList<TagGroup>(), vm.state.value!!.memberTagGroups)
    }

    @Test
    fun clearOwnTags_keepsOnlyTheRatingThenReloads() {
        val vm = loadedVm()
        tankTags = "rating:⭐⭐⭐⭐" // what the server holds once the PUT lands

        vm.clearOwnTags()

        awaitUntil { putTags.size == 1 }
        assertEquals("rating:⭐⭐⭐⭐", putTags.single())
        awaitUntil { vm.state.value?.tags == "rating:⭐⭐⭐⭐" } // reloaded server truth
        assertTrue(categoryCalls.isEmpty())
    }

    @Test
    fun clearOwnTags_isIgnoredOffline() {
        fullStatus = 500
        val vm = newVm(offline = OfflineTank("T", listOf(archive(ID_A, "a", 10))))
        vm.load()
        awaitSettled(vm)

        vm.clearOwnTags()

        awaitViewModelIdle(vm)
        assertTrue(putTags.isEmpty())
    }

    @Test
    fun resetCategories_resetsToTheMembersThenReloadsWithoutTouchingTags() {
        val vm = loadedVm()

        vm.resetCategories()

        awaitUntil { categoryCalls.isNotEmpty() }
        assertEquals(listOf("reset $TANK 3"), categoryCalls)
        awaitUntil { vm.loadState.value is LoadState.Loaded && !vm.state.value!!.offline }
        assertTrue(putTags.isEmpty())
    }

    @Test
    fun load_heartFollowsStaticCategoriesOnly() {
        val vm = newVm()
        vm.load()
        awaitSettled(vm)
        awaitUntil { vm.favoriteState.value != null }

        val fav = vm.favoriteState.value!!
        assertTrue(fav.isFavorited)
        assertEquals("Favs", fav.name)
        // Audit C16: the per-id endpoint answers; the full list is never fetched.
        assertEquals(0, fullCategoryListRequests.get())
    }

    @Test
    fun load_heartFallsBackToFullListWhenServerRejectsTankId() {
        // Servers before 0.9.81 validate the path id as a 40-char arcid.
        archiveCategoriesStatus = 400
        val vm = newVm()
        vm.load()
        awaitSettled(vm)
        awaitUntil { vm.favoriteState.value != null }

        val fav = vm.favoriteState.value!!
        assertTrue(fav.isFavorited)
        assertEquals("Favs", fav.name)
        assertEquals(1, fullCategoryListRequests.get())
    }

    @Test
    fun load_categoriesFailureIsNonFatal() {
        categoriesStatus = 500
        archiveCategoriesStatus = 500
        val vm = newVm()
        vm.load()
        awaitSettled(vm)

        assertTrue(vm.loadState.value is LoadState.Loaded)
        assertEquals(3, vm.state.value!!.members.size)
        assertNull(vm.favoriteState.value)
    }

    @Test
    fun load_fetchFailureFallsBackToDownloadedSnapshot() {
        fullStatus = 500
        val snapshot = OfflineTank(
            name = "Offline Tank",
            members = listOf(archive(ID_B, "b", 20), archive(ID_A, "a", 10)),
        )
        val vm = newVm(offline = snapshot)
        vm.load()
        awaitSettled(vm)

        assertTrue(vm.loadState.value is LoadState.Loaded)
        val state = vm.state.value!!
        assertTrue(state.offline)
        assertEquals("Offline Tank", state.name)
        assertEquals(listOf(ID_B, ID_A), state.members.map { it.arcid })
        assertEquals(30, state.totalPages)
        assertEquals(listOf(0, 20, 30), state.pageOffsets)
        assertEquals("", state.tags)
        assertNull(vm.favoriteState.value)
    }

    /**
     * Audit 2026-12-18 V-G5: downloaded group rows, history and the shortcut
     * follow the tank through this hand-over; the fixture used to discard it.
     */
    @Test
    fun load_handsTheServersMemberListToTheMembershipFollow_butNotAnOfflineSnapshot() {
        val vm = newVm(offline = OfflineTank("T", listOf(archive(ID_A, "a", 10))))
        vm.load()
        awaitSettled(vm)
        awaitViewModelIdle(vm)

        val url = server.url("").toString().removeSuffix("/")
        val truth = TankMembershipSync.TankTruth(TANK, "My Tank", listOf(ID_A, ID_B, ID_C), progress = 12, pagecount = 60)
        assertEquals(listOf(Triple(0L, url, listOf(truth))), membershipSyncs.toList())

        // The downloaded copy is not server truth: following it would undo changes made elsewhere.
        membershipSyncs.clear()
        fullStatus = 500
        vm.load()
        awaitUntil { vm.state.value?.offline == true }
        awaitViewModelIdle(vm)
        assertTrue(membershipSyncs.isEmpty())
    }

    /**
     * Audit 2026-12-18 V-G3: tank ids are timestamps and can repeat across
     * servers. The offline fallback reads the real download tables here, and
     * must open only the copy downloaded from the tank's own server.
     */
    @Test
    fun load_fetchFailure_opensTheDownloadedCopyOfItsOwnServerOnly() {
        fullStatus = 500
        Settings.initialize(ctx)
        val db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        try {
            val downloads = DownloadDbRepository(db.archiveLocalStateDao(), db.downloadDao(), db)
            val history = HistoryRepository(db.archiveLocalStateDao(), db)
            ServiceRegistry.overrideForTest(
                data = object : IDataModule by ServiceRegistry.dataModule {
                    override val downloadDbRepository: DownloadDbRepository get() = downloads
                    override val historyRepository: HistoryRepository get() = history
                },
            )
            runBlocking {
                for ((id, pages) in listOf(ID_A to 10, ID_B to 20)) {
                    downloads.putDownloadInfo(
                        DownloadInfo().apply {
                            arcid = id; title = id; serverProfileId = 2L; pagecount = pages; state = DownloadState.FINISH
                        }
                    )
                }
                downloads.putTankGroup(TANK, serverProfileId = 2L, name = "Saved", memberIdsInOrder = listOf(ID_B, ID_A))
                // The same archives were read on server 1 (archive ids are content hashes),
                // so its rows could fill the other server's group.
                history.putHistoryInfo(archive(ID_A, "a", 10).copy(serverProfileId = 1L))
                history.putHistoryInfo(archive(ID_B, "b", 20).copy(serverProfileId = 1L))
            }
            fun vmFor(profileId: Long) = TankDetailViewModel(
                baseUrlResolver = { ServerSession.getServerUrl()!! }, membershipSync = { _, _, _ -> },
            ).also {
                it.init(TANK, "Seed Name", profileId)
                it.load()
                awaitSettled(it)
            }

            val own = vmFor(2L).state.value!!
            assertTrue(own.offline)
            assertEquals("Saved", own.name)
            assertEquals(listOf(ID_B to 20, ID_A to 10), own.members.map { it.arcid to it.pagecount })

            val other = vmFor(1L)
            assertTrue("${other.loadState.value}", other.loadState.value is LoadState.Error)
            assertNull(other.state.value)
        } finally {
            db.close()
        }
    }

    @Test
    fun load_fetchFailureWithoutSnapshotIsAnError() {
        fullStatus = 500
        val vm = newVm(offline = null)
        vm.load()
        awaitSettled(vm)

        assertTrue(vm.loadState.value is LoadState.Error)
        assertNull(vm.state.value)
    }

    @Test
    fun load_404FlipsSupportGateAndReportsUnsupported() {
        fullStatus = 404
        val vm = newVm(offline = null)
        vm.load()
        awaitSettled(vm)

        assertTrue(vm.loadState.value is LoadState.Unsupported)
        assertTrue(TankoubonSupportGate.isUnsupported(ServerSession.getServerUrl()!!))
    }

    @Test
    fun load_404WithSnapshotStillOpensOffline() {
        fullStatus = 404
        val vm = newVm(offline = OfflineTank("T", listOf(archive(ID_A, "a", 10))))
        vm.load()
        awaitSettled(vm)

        assertTrue(vm.loadState.value is LoadState.Loaded)
        assertTrue(vm.state.value!!.offline)
    }

    @Test
    fun load_appendsFullDataMembersThatArchivesDoesNotList() {
        extraMember = true
        val vm = loadedVm()

        assertEquals(listOf(ID_A, ID_B, ID_C, ID_D), vm.state.value!!.memberIds)
        assertEquals(65, vm.state.value!!.totalPages)
    }

    @Test
    fun load_successMarksTheServerSupportedAndRevalidatesTheCover() {
        val before = TankCoverCacheStamp.generation
        val vm = loadedVm()

        assertEquals(TankoubonSupportGate.Support.SUPPORTED, TankoubonSupportGate.support(ServerSession.getServerUrl()!!))
        assertTrue("fresh server truth re-keys the cover", TankCoverCacheStamp.generation > before)
        assertFalse(vm.state.value!!.offline)
    }

    @Test
    fun load_missingGeneratedCoverElectsTheFirstMember() {
        thumbStatus = 202
        val vm = loadedVm()

        assertEquals(ID_A, vm.state.value!!.coverFallbackMember?.arcid)
    }

    @Test
    fun load_generatedCoverOrFailedProbeKeepsTheTankCover() {
        assertNull(loadedVm().state.value!!.coverFallbackMember)

        thumbStatus = 500
        val vm = loadedVm()
        assertTrue(vm.loadState.value is LoadState.Loaded)
        assertNull("a probe failure is not a missing cover", vm.state.value!!.coverFallbackMember)
    }

    @Test
    fun load_heartSkipsDynamicCategoriesTheServerReports() {
        archiveCategoriesJson = """[{"id":"SET_DYN","name":"Dyn","archives":[],"pinned":"0","search":"foo"},""" +
            """{"id":"SET_STATIC","name":"Favs","archives":["$TANK"],"pinned":"0","search":""}]"""
        val vm = loadedVm()
        awaitUntil { vm.favoriteState.value != null }

        assertEquals("Favs", vm.favoriteState.value!!.name)
    }

    @Test
    fun load_heartIsEmptyWhenNoStaticCategoryHoldsTheTank() {
        archiveCategoriesJson = "[]"
        val vm = loadedVm()
        awaitUntil { vm.favoriteState.value != null }

        assertFalse(vm.favoriteState.value!!.isFavorited)
        assertNull(vm.favoriteState.value!!.name)
    }

    @Test
    fun init_isIdempotent() {
        val vm = newVm()
        vm.init("TANK_other", "Other", profileId = 9L)
        assertEquals(TANK, vm.tankId)
        assertEquals(0L, vm.profileId)
        assertEquals("Seed Name", vm.seedName)
    }

    // ---- rating (spec §4.2) ----

    private fun loadedVm(): TankDetailViewModel {
        val vm = newVm()
        vm.load()
        awaitSettled(vm)
        return vm
    }

    @Test
    fun submitRating_putsWholeTagStringWithRatingSlotReplaced() {
        val vm = loadedVm()
        val ratingEvents = CopyOnWriteArrayList<com.lanraragi.reader.event.ArchiveRatingChangedEvent>()
        val collector = kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.Dispatchers.Unconfined).launch {
            com.lanraragi.reader.event.AppEventBus.archiveRatingChangedEvent.collect { ratingEvents += it }
        }

        vm.submitRating(2f)

        // Optimistic: the state shows the new rating before the PUT lands.
        assertEquals(2f, vm.state.value!!.rating, 0f)
        awaitUntil { putTags.size == 1 }
        assertEquals("artist:foo, language:english, rating:⭐⭐", putTags.single())
        assertEquals(
            "a rating PUT sends the tag string only",
            setOf("tags"),
            Json.parseToJsonElement(putBodies.single()).jsonObject.getValue("metadata").jsonObject.keys,
        )
        assertFalse(Json.parseToJsonElement(putBodies.single()).jsonObject.containsKey("archives"))
        assertEquals(listOf("artist", "language", "rating"), vm.state.value!!.tagGroups.map { it.namespace })
        // The saved rating is announced to covered list scenes.
        awaitUntil { ratingEvents.isNotEmpty() }
        assertEquals(2f, ratingEvents.single().rating, 0f)
        collector.cancel()
    }

    @Test
    fun submitRating_failureRollsBackTagsAndReportsError() {
        putStatus = 500
        val vm = loadedVm()
        val errors = vm.ratingError.collectInto(eventScope)

        vm.submitRating(1f)

        awaitUntil { errors.size == 1 }
        assertEquals("artist:foo, rating:4, language:english", vm.state.value!!.tags)
        assertEquals(4f, vm.state.value!!.rating, 0f)
    }

    @Test
    fun submitRating_failureWhileTheViewIsGone_isReportedToTheNextView() {
        putStatus = 500
        val vm = loadedVm()

        vm.submitRating(1f)
        awaitViewModelIdle(vm)

        val errors = vm.ratingError.collectInto(eventScope)
        awaitUntil { errors.isNotEmpty() }
        assertEquals(1, errors.size)
    }

    @Test
    fun submitRating_sameValueIsANoOp() {
        val vm = loadedVm()

        vm.submitRating(4f)

        awaitViewModelIdle(vm)
        assertTrue(putTags.isEmpty())
    }

    @Test
    fun submitRating_zeroStripsTheRatingTag() {
        val vm = loadedVm()

        vm.submitRating(0f)

        awaitUntil { putTags.size == 1 }
        assertEquals("artist:foo, language:english", putTags.single())
        assertEquals(-1f, vm.state.value!!.rating, 0f)
    }

    @Test
    fun submitRating_isIgnoredOffline() {
        fullStatus = 500
        val vm = newVm(offline = OfflineTank("T", listOf(archive(ID_A, "a", 10))))
        vm.load()
        awaitSettled(vm)

        vm.submitRating(3f)

        awaitViewModelIdle(vm)
        assertTrue(putTags.isEmpty())
        assertEquals("", vm.state.value!!.tags)
    }

    // ---- delete (spec §4.8) ----

    @Test
    fun deleteTank_deletesServerSideThenForgetsCoverAndDissolvesGroup() {
        val vm = loadedVm()
        val events = vm.events.collectInto(eventScope)

        vm.deleteTank()

        awaitUntil { events.any { it is TankDetailViewModel.Event.Deleted } }
        assertEquals(1, deletes.get())
        assertEquals(listOf(TANK), forgotten)
        assertEquals(listOf(TANK), dissolved)
        assertEquals("categories cleared before the DELETE", listOf("dissolve $TANK My Tank deletes=0"), categoryCalls)
    }

    @Test
    fun deleteTank_whileTheViewIsGone_stillClosesTheNextView() {
        val vm = loadedVm()

        vm.deleteTank()
        awaitViewModelIdle(vm)

        val events = vm.events.collectInto(eventScope)
        awaitUntil { events.isNotEmpty() }
        assertEquals(listOf<TankDetailViewModel.Event>(TankDetailViewModel.Event.Deleted), events.toList())
    }

    @Test
    fun deleteTank_failureReportsErrorAndTouchesNothingLocal() {
        deleteStatus = 500
        val vm = loadedVm()
        val events = vm.events.collectInto(eventScope)

        vm.deleteTank()

        awaitUntil { events.any { it is TankDetailViewModel.Event.Error } }
        assertTrue(events.none { it is TankDetailViewModel.Event.Deleted })
        assertTrue(forgotten.isEmpty())
        assertTrue(dissolved.isEmpty())
    }

    @Test
    fun deleteTank_tellsTheListsTheTankIsGone_onlyOnceTheDeleteSucceeded() {
        // The gallery list drops the tank's row on this event (#98).
        val deleted = AppEventBus.archiveDeletedEvent.collectInto(eventScope)
        deleteStatus = 500
        val vm = loadedVm()
        val events = vm.events.collectInto(eventScope)
        vm.deleteTank()
        awaitUntil { events.any { it is TankDetailViewModel.Event.Error } }

        deleteStatus = 200
        vm.deleteTank()

        awaitUntil { events.any { it is TankDetailViewModel.Event.Deleted } }
        awaitUntil(message = "no deletion event") { deleted.isNotEmpty() }
        assertEquals(listOf(ArchiveDeletedEvent(TANK)), deleted.toList())
    }

    @Test
    fun deleteTank_isIgnoredOffline() {
        fullStatus = 500
        val vm = newVm(offline = OfflineTank("T", listOf(archive(ID_A, "a", 10))))
        vm.load()
        awaitSettled(vm)

        vm.deleteTank()

        awaitViewModelIdle(vm)
        assertEquals(0, deletes.get())
    }

    private fun archive(id: String, title: String, pages: Int) = Archive(
        arcid = id, title = title, tags = emptyMap(), pagecount = pages, progress = 0,
        extension = "zip", filename = "$id.zip", thumbnailUrl = "", rating = 0f, isnew = false,
        lastreadtime = 0L, summary = null, serverProfileId = 0L,
    )

    private companion object {
        const val TANK = "TANK_1700000000"
        val ID_A = "a".repeat(40)
        val ID_B = "b".repeat(40)
        val ID_C = "c".repeat(40)
        val ID_D = "d".repeat(40)
    }
}
