package com.lanraragi.reader.ui.scene.gallery.list

import com.lanraragi.reader.installActiveServer
import com.lanraragi.reader.archive.BatchOp
import android.content.Context
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.awaitViewModelIdle
import com.lanraragi.reader.stubAppModule
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.event.AppEventBus
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.server.ServerConnection
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.domain.Tankoubon
import com.lanraragi.reader.tankoubon.TankCoverChoiceStore
import com.lanraragi.reader.tankoubon.TankListCache
import com.lanraragi.reader.tankoubon.TankMemberPlacement
import com.lanraragi.reader.tankoubon.TankMembershipService
import com.lanraragi.reader.tankoubon.TankRecentStore
import com.lanraragi.reader.tankoubon.TankRepository
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Tests for [GalleryListViewModel]'s multi-select batch executor: per-item
 * fault isolation, aggregate result reporting, ArchiveDeletedEvent fan-out on
 * delete, and the bounded-concurrency cap.
 *
 * Uses a path-based MockWebServer [Dispatcher] (arcid in path) rather than
 * enqueue order because batch items run concurrently and completion order is
 * nondeterministic. The batch download path (runBatchDownload) is NOT covered
 * here: it is a trivial main-thread enqueue loop, and [com.lanraragi.reader.download.DownloadManager]
 * is a final class that can only be exercised with the full Room + Settings +
 * IDataModule scaffolding of DownloadsViewModelTest — whose init-time network
 * sync would also pollute this class's MockWebServer request accounting.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class GalleryListViewModelBatchTest {

    private lateinit var ctx: Context
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        ctx = ApplicationProvider.getApplicationContext()
        server = MockWebServer()
        server.start()

        SecureCredentialStore.initialize(ctx)
        SecureCredentialStore.initializeForTesting(
            ctx.getSharedPreferences("batch_vm_test", Context.MODE_PRIVATE)
        )

        val client = OkHttpClient.Builder()
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .writeTimeout(5, TimeUnit.SECONDS)
            .build()
        val testNetworkModule = stubNetworkModule(client, File(ctx.cacheDir, "batch-test-cache"))
        ServiceRegistry.initializeForTest(network = testNetworkModule)
        // After initializeForTest, which starts from a clean registry.
        installActiveServer(server.url("").toString().removeSuffix("/"))
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        SecureCredentialStore.clear()
        TankListCache.invalidate(mockBaseUrl())
        server.shutdown()
    }

    // ─── helpers ─────────────────────────────────────────────────────────

    private fun mockBaseUrl() = server.url("").toString().removeSuffix("/")

    /** VM with the server connection pinned to the MockWebServer (no profile registry needed). */
    private fun newVm(vm: GalleryListViewModel = GalleryListViewModel()): GalleryListViewModel = vm.apply {
        connectionFor = { ServerConnection(it, mockBaseUrl(), ServiceRegistry.networkModule.okHttpClient) }
        tankMembership = memoryMembership()
    }

    /**
     * The tank follow-ups on in-memory stores. Tag materialization has its own
     * wire tests (TankTagSyncerTest): [afterAddSync] keeps the request counts
     * here about the membership writes.
     */
    private fun memoryMembership(
        afterAddSync: suspend (ServerConnection, String, String, List<String>) -> Unit = { _, _, _, _ -> },
    ) = TankMembershipService(
        recentStore = TankRecentStore(
            object : TankRecentStore.Storage {
                private var value: String? = null
                override fun read(): String? = value
                override fun write(value: String?) {
                    this.value = value
                }
            }
        ),
        placement = memoryPlacement(),
        afterAddSync = afterAddSync,
    )

    private fun jsonResponse(code: Int, body: String) = MockResponse()
        .setResponseCode(code)
        .addHeader("Content-Type", "application/json")
        .setBody(body)

    private fun archiveOf(arcid: String, title: String = "Title-${arcid.take(4)}") = Archive(
        arcid = arcid,
        title = title,
        tags = emptyMap(),
        pagecount = 1,
        progress = 0,
        extension = "zip",
        filename = "t.zip",
        thumbnailUrl = "",
        rating = 0f,
        isnew = true,
        lastreadtime = 0L,
        summary = null,
        serverProfileId = 0L,
    )

    /**
     * Subscribe to [GalleryListViewModel.batchResultEvent] BEFORE triggering the
     * batch (the flow has no replay), then await the one-shot result.
     *
     * The collector runs on [Dispatchers.Default] so that [withTimeout] uses
     * real time — on the test scheduler the 10s would elapse in virtual time
     * the moment the scheduler idles, while the real OkHttp/MockWebServer IO
     * is still in flight. UNDISPATCHED start guarantees the subscription is
     * registered before [trigger] runs.
     */
    private suspend fun TestScope.awaitBatchResult(
        vm: GalleryListViewModel,
        trigger: () -> Unit,
    ): GalleryListViewModel.BatchResult {
        val deferred = async(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
            withTimeout(RESULT_TIMEOUT_MS) { vm.batchResultEvent.first() }
        }
        trigger()
        return deferred.await()
    }

    // ─── tests ───────────────────────────────────────────────────────────

    @Test
    fun `clearNew batch aggregates per-item results and isolates failures`() = runTest {
        // 200 for arcids A and C, 500 for B — path-based dispatch because the
        // batch runs concurrently and request order is nondeterministic.
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                return if (ARC_B in path) {
                    jsonResponse(500, """{"success":0,"error":"boom"}""")
                } else {
                    jsonResponse(200, """{"success":1}""")
                }
            }
        }

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(
                BatchOp.ClearNew,
                listOf(archiveOf(ARC_A), archiveOf(ARC_B), archiveOf(ARC_C)),
            )
        }

        assertEquals(BatchOp.ClearNew, result.op)
        assertEquals(listOf(ARC_A, ARC_C), result.succeeded)
        assertEquals(1, result.failed.size)
        assertEquals(ARC_B, result.failed[0].arcid)
        // The result is emitted inside the batch's try and progress resets in its
        // finally, so a collector may see the result first: wait for idle.
        // The reset runs on an IO thread, so wait in real time: a withTimeout on
        // the test scheduler fires at once when it idles before that reset (#84).
        withContext(Dispatchers.Default) {
            withTimeout(5_000) { vm.batchProgress.first { it == null } }
        }
    }

    @Test
    fun `delete batch posts ArchiveDeletedEvent per success and reports server-rejected items as failures`() =
        runTest {
            // A → deleted; B → HTTP 200 but success:0 (server-side rejection,
            // e.g. file locked) which deleteArchive maps to an IOException.
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return if (ARC_B in path) {
                        jsonResponse(200, """{"success":0,"error":"locked"}""")
                    } else {
                        jsonResponse(200, """{"success":1,"filename":"x"}""")
                    }
                }
            }

            val deletedEvents = CopyOnWriteArrayList<String>()
            val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
                AppEventBus.archiveDeletedEvent.collect { deletedEvents += it.arcid }
            }

            val vm = newVm()
            val result = awaitBatchResult(vm) {
                vm.runBatch(
                    BatchOp.DeleteArchives,
                    listOf(archiveOf(ARC_A), archiveOf(ARC_B)),
                )
            }
            advanceUntilIdle() // drain pending collector resumptions before asserting
            collectJob.cancel()

            assertEquals("exactly one delete event, for A", listOf(ARC_A), deletedEvents)
            assertEquals(listOf(ARC_A), result.succeeded)
            assertEquals(1, result.failed.size)
            assertEquals(ARC_B, result.failed[0].arcid)
            assertTrue(
                "failure reason should carry the server error, was '${result.failed[0].reason}'",
                result.failed[0].reason.contains("locked"),
            )
        }

    @Test
    fun `deleteTanks batch runs the tank delete sequence and posts ArchiveDeletedEvent per deleted tank`() =
        runTest {
            // #105: an open tank detail page closes on this event, so a tank the
            // server refused to delete must not post one.
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse =
                    if (OTHER_TANK_ID in request.path.orEmpty()) {
                        jsonResponse(500, """{"success":0,"error":"boom"}""")
                    } else {
                        jsonResponse(200, """{"success":1}""")
                    }
            }
            val dissolved = CopyOnWriteArrayList<String>()
            val deletedEvents = CopyOnWriteArrayList<String>()
            val collectJob = launch(start = CoroutineStart.UNDISPATCHED) {
                AppEventBus.archiveDeletedEvent.collect { deletedEvents += it.arcid }
            }

            val vm = newVm().apply {
                tanks = TankRepository(
                    { _, _, _ -> },
                    deleteSteps = TankRepository.DeleteSteps(
                        clearCategories = { _, _, _, _ -> true },
                        forgetCoverChoice = {},
                        dissolveDownloadGroup = { dissolved += it },
                    ),
                )
            }
            val result = awaitBatchResult(vm) {
                vm.runBatch(BatchOp.DeleteTanks, listOf(archiveOf(TANK_ID), archiveOf(OTHER_TANK_ID)))
            }
            advanceUntilIdle() // drain pending collector resumptions before asserting
            collectJob.cancel()

            assertEquals(listOf(TANK_ID), result.succeeded)
            assertEquals(listOf(OTHER_TANK_ID), result.failed.map { it.arcid })
            assertEquals("exactly one delete event, for the deleted tank", listOf(TANK_ID), deletedEvents)
            assertEquals(listOf(TANK_ID), dissolved)
        }

    @Test
    fun `batch respects concurrency cap`() = runTest {
        val inFlight = AtomicInteger(0)
        val maxParallel = AtomicInteger(0)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val now = inFlight.incrementAndGet()
                maxParallel.updateAndGet { maxOf(it, now) }
                try {
                    // Hold each request long enough for the others to pile up.
                    Thread.sleep(50)
                } finally {
                    inFlight.decrementAndGet()
                }
                return jsonResponse(200, """{"success":1}""")
            }
        }

        val archives = (0 until 12).map { archiveOf(it.toString().padStart(40, '0')) }
        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(BatchOp.ClearNew, archives)
        }

        assertEquals(12, result.succeeded.size)
        assertTrue("no failures expected, got ${result.failed}", result.failed.isEmpty())
        assertTrue(
            "observed parallelism ${maxParallel.get()} exceeds the cap of 4",
            maxParallel.get() <= 4,
        )
    }

    // ─── tank cover seeding (AddToTankoubon) ─────────────────────────────
    //
    // The server's append endpoint (PUT /api/tankoubons/{id}/{archive}) never
    // queues thumbnail generation — only the whole-list JSON PUT does. So a
    // tank populated purely through appends serves the placeholder forever
    // unless the client explicitly sets a cover. Mirroring the web client,
    // the batch seeds the cover from global page 1 after the first successful
    // add into a previously-empty tank.

    /** Records "METHOD path" for every request; 200/success for all. */
    private fun recordingDispatcher(
        paths: CopyOnWriteArrayList<String>,
        respond: (RecordedRequest) -> MockResponse = { jsonResponse(200, """{"success":1}""") },
    ) = object : Dispatcher() {
        override fun dispatch(request: RecordedRequest): MockResponse {
            paths += "${request.method} ${request.path}"
            return respond(request)
        }
    }

    @Test
    fun `addToTankoubon batch on a previously-empty tank seeds the cover once, after the adds`() = runTest {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = recordingDispatcher(paths)

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(
                BatchOp.AddToTankoubon(TANK_ID, wasEmpty = true),
                listOf(archiveOf(ARC_A), archiveOf(ARC_B)),
            )
        }

        assertEquals(listOf(ARC_A, ARC_B), result.succeeded)
        val thumbPut = "PUT /api/tankoubons/$TANK_ID/thumbnail?page=1"
        assertEquals(
            "exactly one cover-seed request, got: $paths",
            1,
            paths.count { it == thumbPut },
        )
        assertEquals("cover seed must come after both adds", paths.size - 1, paths.indexOf(thumbPut))
    }

    @Test
    fun `addToTankoubon result carries the picked tank name for the merge animation`() = runTest {
        server.dispatcher = recordingDispatcher(CopyOnWriteArrayList())

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(
                BatchOp.AddToTankoubon(TANK_ID, wasEmpty = false, tankName = "Vol. 1"),
                listOf(archiveOf(ARC_A)),
            )
        }

        val op = result.op as BatchOp.AddToTankoubon
        assertEquals(TANK_ID, op.tankId)
        assertEquals("Vol. 1", op.tankName)
    }

    @Test
    fun `addToTankoubon skips archives the picker saw as members and reports them`() = runTest {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = recordingDispatcher(paths)

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(
                BatchOp.AddToTankoubon(TANK_ID, knownMembers = setOf(ARC_A)),
                listOf(archiveOf(ARC_A), archiveOf(ARC_B)),
            )
        }

        assertEquals(listOf(ARC_B), result.succeeded)
        assertEquals(listOf(ARC_A), result.alreadyMembers)
        assertTrue("no append for the existing member, got: $paths", paths.none { it.endsWith("/$ARC_A") })
    }

    @Test
    fun `addToTankoubon drops the cached tank list so the detail row shows the new count`() = runTest {
        // A hand-ordered tank (Vol 3 before Vol 2): placement reads it and
        // writes nothing, so its own cache drop cannot stand in for the fix.
        val paths = CopyOnWriteArrayList<String>()
        val members = tankFullDispatcher(paths, listOf(ARC_C, ARC_B, ARC_A))
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                if (request.method == "GET" && request.path == "/api/tankoubons") {
                    jsonResponse(200, """{"result":[{"id":"$TANK_ID","name":"T","archives":["$ARC_C","$ARC_B","$ARC_A"]}],"total":1,"filtered":1}""")
                } else {
                    members.dispatch(request)
                }
        }
        // What the picker cached just before the batch: the tank with one member.
        TankListCache.put(mockBaseUrl(), listOf(Tankoubon(TANK_ID, "T", listOf(ARC_C, ARC_B))))

        val vm = newVm()
        awaitBatchResult(vm) {
            vm.runBatch(BatchOp.AddToTankoubon(TANK_ID, wasEmpty = false), listOf(archiveOf(ARC_A)))
        }

        assertTrue("placement must not rewrite the order, got: $paths", paths.none { it == "PUT /api/tankoubons/$TANK_ID" })
        val cached = TankListCache.get(ServiceRegistry.networkModule.okHttpClient, mockBaseUrl())
        assertEquals(listOf(ARC_C, ARC_B, ARC_A), cached.single().archives)
    }

    @Test
    fun `addToTankoubon hands the tank and its added members to the tag and category sync`() = runTest {
        server.dispatcher = recordingDispatcher(CopyOnWriteArrayList())
        val synced = CopyOnWriteArrayList<String>()

        val vm = newVm().apply {
            tankMembership = memoryMembership { _, tankId, tankName, added -> synced += "$tankId $tankName $added" }
        }
        awaitBatchResult(vm) {
            vm.runBatch(
                BatchOp.AddToTankoubon(TANK_ID, wasEmpty = true, tankName = "T"),
                listOf(archiveOf(ARC_A, "Vol 1"), archiveOf(ARC_B, "Vol 2")),
            )
        }

        assertEquals(listOf("$TANK_ID T [$ARC_A, $ARC_B]"), synced)
    }

    // ─── tank mode (rows are TANK_ entries) ───────────────────────────────

    /** /full answers with members [order] titled so that ARC_A < ARC_B < ARC_C by title. */
    private fun tankFullDispatcher(paths: CopyOnWriteArrayList<String>, order: List<String>) =
        recordingDispatcher(paths) { request ->
            if (request.method == "GET" && request.path!!.contains("/full")) {
                val ids = order.joinToString(",") { "\"$it\"" }
                val data = order.joinToString(",") { id ->
                    val title = mapOf(ARC_A to "Vol 1", ARC_B to "Vol 2", ARC_C to "Vol 3").getValue(id)
                    """{"arcid":"$id","title":"$title","tags":"","isnew":"false","extension":"zip","pagecount":1,"progress":0,"lastreadtime":0}"""
                }
                jsonResponse(200, """{"result":{"id":"$TANK_ID","name":"T","archives":[$ids],"full_data":[$data]},"total":3,"filtered":3}""")
            } else {
                jsonResponse(200, """{"success":1}""")
            }
        }

    @Test
    fun `sortTanks puts the episode order and reports the previous order for undo`() = runTest {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = tankFullDispatcher(paths, listOf(ARC_C, ARC_A, ARC_B))

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(BatchOp.SortTanks, listOf(archiveOf(TANK_ID)))
        }

        assertEquals(listOf(TANK_ID), result.succeeded)
        assertEquals(mapOf(TANK_ID to listOf(ARC_C, ARC_A, ARC_B)), result.tankUndoOrders)
        assertTrue("one order PUT expected, got: $paths", paths.contains("PUT /api/tankoubons/$TANK_ID"))
    }

    @Test
    fun `sortTanks on an already sorted tank writes nothing and offers no undo`() = runTest {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = tankFullDispatcher(paths, listOf(ARC_A, ARC_B, ARC_C))

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(BatchOp.SortTanks, listOf(archiveOf(TANK_ID)))
        }

        assertEquals(listOf(TANK_ID), result.succeeded)
        assertTrue(result.tankUndoOrders.isEmpty())
        assertTrue("no PUT expected, got: $paths", paths.none { it.startsWith("PUT") })
    }

    // ─── title order (owner decision 2026-11-29) ───────────────────────────

    private fun memoryPlacement() = TankMemberPlacement(
        choices = TankCoverChoiceStore(
            object : TankCoverChoiceStore.Storage {
                override fun read(): String? = null
                override fun write(value: String?) = Unit
            }
        ),
        reapplyDelayMs = 0,
    )

    @Test
    fun `addToTankoubon appends a new tank's members in title order and reports it sorted`() = runTest {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = recordingDispatcher(paths)

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(
                BatchOp.AddToTankoubon(TANK_ID, wasEmpty = true),
                listOf(archiveOf(ARC_A, "作品 第2话"), archiveOf(ARC_B, "作品 第1话")),
            )
        }

        assertEquals(listOf(ARC_B, ARC_A), result.succeeded)
        val appends = paths.filter { it.endsWith("/$ARC_A") || it.endsWith("/$ARC_B") }
        assertEquals(listOf("PUT /api/tankoubons/$TANK_ID/$ARC_B", "PUT /api/tankoubons/$TANK_ID/$ARC_A"), appends)
        assertTrue(result.tankSorted)
    }

    @Test
    fun `addToTankoubon slots the new member into a tank that was sorted`() = runTest {
        val paths = CopyOnWriteArrayList<String>()
        // The server holds A, C and the just-appended B (Vol 1, Vol 3, Vol 2).
        server.dispatcher = tankFullDispatcher(paths, listOf(ARC_A, ARC_C, ARC_B))

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(BatchOp.AddToTankoubon(TANK_ID, wasEmpty = false), listOf(archiveOf(ARC_B)))
        }

        assertTrue("whole-list PUT expected, got: $paths", paths.contains("PUT /api/tankoubons/$TANK_ID"))
        assertTrue(result.tankSorted)
    }

    @Test
    fun `addToTankoubon leaves a hand-ordered tank's order alone`() = runTest {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = tankFullDispatcher(paths, listOf(ARC_C, ARC_A, ARC_B))

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(BatchOp.AddToTankoubon(TANK_ID, wasEmpty = false), listOf(archiveOf(ARC_B)))
        }

        assertTrue("no whole-list PUT expected, got: $paths", paths.none { it == "PUT /api/tankoubons/$TANK_ID" })
        assertFalse(result.tankSorted)
    }

    @Test
    fun `addToTankoubon batch on a non-empty tank never touches the cover`() = runTest {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = recordingDispatcher(paths)

        val vm = newVm()
        awaitBatchResult(vm) {
            vm.runBatch(
                BatchOp.AddToTankoubon(TANK_ID, wasEmpty = false),
                listOf(archiveOf(ARC_A)),
            )
        }

        assertTrue("no thumbnail request expected, got: $paths", paths.none { "thumbnail" in it })
    }

    @Test
    fun `cover is not seeded when every add failed`() = runTest {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = recordingDispatcher(paths) { jsonResponse(500, """{"success":0}""") }

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(
                BatchOp.AddToTankoubon(TANK_ID, wasEmpty = true),
                listOf(archiveOf(ARC_A)),
            )
        }

        assertTrue(result.succeeded.isEmpty())
        assertTrue("no thumbnail request expected, got: $paths", paths.none { "thumbnail" in it })
    }

    @Test
    fun `a failed cover seed is cosmetic and does not taint the batch result`() = runTest {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = recordingDispatcher(paths) { request ->
            if ("thumbnail" in request.path.orEmpty()) {
                jsonResponse(500, """{"success":0,"error":"boom"}""")
            } else {
                jsonResponse(200, """{"success":1}""")
            }
        }

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(
                BatchOp.AddToTankoubon(TANK_ID, wasEmpty = true),
                listOf(archiveOf(ARC_A)),
            )
        }

        assertEquals(listOf(ARC_A), result.succeeded)
        assertTrue("seed failure must not surface as a batch failure", result.failed.isEmpty())
    }

    // ─── batch lifetime ──────────────────────────────────────────────────

    @Test
    fun `closing the list mid-batch does not cut off the remaining writes`() {
        val paths = CopyOnWriteArrayList<String>()
        val firstHeld = CountDownLatch(1)
        val release = CountDownLatch(1)
        server.dispatcher = recordingDispatcher(paths) { request ->
            if (request.path.orEmpty().endsWith("/$ARC_A")) {
                firstHeld.countDown()
                release.await(RESULT_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            }
            jsonResponse(200, """{"success":1}""")
        }
        val store = ViewModelStore()
        val vm = newVm(ViewModelProvider.create(store)[GalleryListViewModel::class])

        // Sequential op: the second append only starts after the first returns.
        vm.runBatch(
            BatchOp.AddToTankoubon(TANK_ID),
            listOf(archiveOf(ARC_A), archiveOf(ARC_B)),
        )
        assertTrue("first append never reached the server", firstHeld.await(RESULT_TIMEOUT_MS, TimeUnit.MILLISECONDS))
        store.clear() // the list scene that started the batch is gone
        release.countDown()

        awaitUntil(message = "the second append was cut off: $paths") {
            paths.any { it == "PUT /api/tankoubons/$TANK_ID/$ARC_B" }
        }
    }

    // ─── category, tank download, undo ───────────────────────────────────

    @Test
    fun `addToCategory batch puts each archive into the category`() = runTest {
        val paths = CopyOnWriteArrayList<String>()
        server.dispatcher = recordingDispatcher(paths)

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(
                BatchOp.AddToCategory(CATEGORY_ID),
                listOf(archiveOf(ARC_A), archiveOf(ARC_B)),
            )
        }

        assertEquals(setOf(ARC_A, ARC_B), result.succeeded.toSet())
        assertEquals(
            setOf("PUT /api/categories/$CATEGORY_ID/$ARC_A", "PUT /api/categories/$CATEGORY_ID/$ARC_B"),
            paths.toSet(),
        )
    }

    @Test
    fun `downloadTanks on an empty tank fails that tank with the empty reason`() = runTest {
        ServiceRegistry.overrideForTest(app = stubAppModule(ctx))
        server.dispatcher = recordingDispatcher(CopyOnWriteArrayList()) {
            jsonResponse(200, """{"result":{"id":"$TANK_ID","name":"T","archives":[],"full_data":[]},"total":0,"filtered":0}""")
        }

        val vm = newVm()
        val result = awaitBatchResult(vm) {
            vm.runBatch(BatchOp.DownloadTanks, listOf(archiveOf(TANK_ID)))
        }

        assertTrue(result.succeeded.isEmpty())
        assertEquals(listOf(TANK_ID), result.failed.map { it.arcid })
        assertEquals(ctx.getString(R.string.error_empty), result.failed[0].reason)
    }

    @Test
    fun `restoreTankOrders puts each previous order back`() {
        val bodies = CopyOnWriteArrayList<String>()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                bodies += "${request.method} ${request.path} ${request.body.readUtf8()}"
                return jsonResponse(200, """{"success":1}""")
            }
        }

        newVm().restoreTankOrders(mapOf(TANK_ID to listOf(ARC_C, ARC_A, ARC_B)), profileId = 0L)

        awaitUntil(message = "no order PUT: $bodies") { bodies.isNotEmpty() }
        assertEquals(
            listOf("PUT /api/tankoubons/$TANK_ID {\"archives\":[\"$ARC_C\",\"$ARC_A\",\"$ARC_B\"]}"),
            bodies,
        )
    }

    @Test
    fun `restoreTankOrders after the profile was deleted does not crash`() {
        // The undo snackbar outlives the profile: connectionFor then throws
        // (OrphanProfileException) and must not escape viewModelScope.
        val requests = CopyOnWriteArrayList<String>()
        server.dispatcher = recordingDispatcher(requests) { jsonResponse(200, """{"success":1}""") }
        val uncaught = CopyOnWriteArrayList<Throwable>()
        val thread = Thread.currentThread()
        val previous = thread.uncaughtExceptionHandler
        thread.uncaughtExceptionHandler = Thread.UncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            val vm = newVm().apply { connectionFor = { throw IllegalStateException("profile $it was deleted") } }
            vm.restoreTankOrders(mapOf(TANK_ID to listOf(ARC_A, ARC_B)), profileId = 42L)
            awaitViewModelIdle(vm)
        } finally {
            thread.uncaughtExceptionHandler = previous
        }

        assertTrue("uncaught: $uncaught", uncaught.isEmpty())
        assertTrue("no write without a connection: $requests", requests.isEmpty())
    }

    private companion object {
        const val CATEGORY_ID = "SET_1700000000"
        val ARC_A = "a".repeat(40)
        val ARC_B = "b".repeat(40)
        val ARC_C = "c".repeat(40)
        const val TANK_ID = "TANK_1688616437"
        const val OTHER_TANK_ID = "TANK_1688616438"
        const val RESULT_TIMEOUT_MS = 10_000L
    }
}
