package com.lanraragi.reader.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.Settings
import com.lanraragi.reader.dao.DownloadInfo
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.MutableStateFlow
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import com.lanraragi.reader.awaitUntil
import java.util.concurrent.CopyOnWriteArrayList
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import com.lanraragi.reader.dao.DownloadFailureReason

/**
 * End-to-end tests of [LRRDownloadWorker] against a MockWebServer (audit
 * 2026-10-04 C09 + C21): page list → pages on disk, and the page retry
 * policy — permanent failures abort the archive without retries, transient
 * ones are retried, corrupt bodies get the bounded retry.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class LRRDownloadWorkerTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var dir: File
    private lateinit var worker: LRRDownloadWorker

    /** Requests per page index. */
    private val pageHits = ConcurrentHashMap<Int, AtomicInteger>()

    /** Answer for page n on its k-th request (1-based). */
    private var pageAnswer: (page: Int, hit: Int) -> MockResponse = { _, _ -> image() }

    private var pageCount = 3

    private var usable = Long.MAX_VALUE

    /** Called on every reported page success (0-based index). */
    private var onSuccess: (index: Int) -> Unit = {}

    /** Answer for the page-list request on its k-th hit (1-based); null = the list. */
    private var filesAnswer: (hit: Int) -> MockResponse? = { null }

    /** The worker's best-effort chapter fetch; counts its calls by default. */
    private val chapterFetches = AtomicInteger()
    private var storeChapters: suspend () -> Unit = {}

    /** What the worker sees of the network; the tests of an outage flip it. */
    private val network = MutableStateFlow(true)

    /** How long one outage may pause the run; [Long.MAX_VALUE] = never give up. */
    private var waitBudgetMillis = Long.MAX_VALUE

    /** How long the worker settles after the network returned before it tries again. */
    private var resumeBackoffMillis = 0L

    /** The page count the app last knew for the archive; null = it never had one. */
    private var knownPagecount: Int? = null

    /** Network-wait edges the worker reported, in order. */
    private val waitEvents = CopyOnWriteArrayList<LRRDownloadWorker.NetworkWaitEvent>()

    /** 0-based indices of the pages reported as failed. */
    private val pageFailures = CopyOnWriteArrayList<Int>()

    /** Arrival time (ms) of each page-list request. */
    private val filesHitTimes = java.util.Collections.synchronizedList(mutableListOf<Long>())

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        Settings.initialize(context)
        dir = tmp.newFolder("Vol 1")
        server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val path = request.path.orEmpty()
                if (request.method == "HEAD") return MockResponse()
                if (path.endsWith("/files")) {
                    filesHitTimes += System.currentTimeMillis()
                    filesAnswer(filesHitTimes.size)?.let { return it }
                    val pages = (1..pageCount).joinToString(",") { "\"./page?path=$it.jpg\"" }
                    return MockResponse().setBody("""{"pages":[$pages]}""")
                }
                val page = Regex("path=(\\d+)\\.jpg").find(path)?.groupValues?.get(1)?.toInt()
                    ?: return MockResponse().setResponseCode(500)
                val hit = pageHits.getOrPut(page) { AtomicInteger() }.incrementAndGet()
                return pageAnswer(page, hit)
            }
        }
        server.start()
    }

    @After
    fun tearDown() {
        if (::worker.isInitialized) worker.cancel()
        server.shutdown()
    }

    private fun image(): MockResponse {
        val bytes = ByteArray(2048).also {
            it[0] = 0xFF.toByte(); it[1] = 0xD8.toByte(); it[2] = 0xFF.toByte()
        }
        return MockResponse().setBody(Buffer().write(bytes))
    }

    private class Result {
        val done = CountDownLatch(1)
        @Volatile var finished = -1
        @Volatile var total = -1
        @Volatile var reason: DownloadFailureReason? = null
        @Volatile var complete = false
    }

    private fun run(): Result {
        val result = start()
        assertTrue("worker never finished", result.done.await(30, TimeUnit.SECONDS))
        return result
    }

    /** Starts the worker and returns at once; [Result.done] opens when it reports its finish. */
    private fun start(): Result {
        val result = Result()
        val client = OkHttpClient()
        val baseUrl = server.url("/").toString()
        val info = DownloadInfo().apply {
            arcid = ARCID
            title = "Vol 1"
        }
        val env = object : LRRDownloadWorker.Env {
            override suspend fun serverUrl(info: DownloadInfo) = baseUrl
            override suspend fun downloadDir(info: DownloadInfo) = dir
            override fun isNetworkAvailable() = network.value
            override val networkAvailability = network
            override fun networkWaitBudget() = NetworkWaitBudget(waitBudgetMillis)
            override val networkResumeBackoffMillis get() = resumeBackoffMillis
            override suspend fun knownPagecount(info: DownloadInfo) = knownPagecount
            override suspend fun existingDownloadDir(info: DownloadInfo) = dir
            override val listClient = client
            override val pageClient = client
            override fun usableBytes(dir: File) = usable
            override fun isForegroundReading() = false
            override suspend fun storeChapters(info: DownloadInfo, serverUrl: String) {
                chapterFetches.incrementAndGet()
                this@LRRDownloadWorkerTest.storeChapters()
            }
        }
        worker = LRRDownloadWorker(ApplicationProvider.getApplicationContext(), info, env)
        worker.listener = object : DownloadWorkerListener {
            override fun onGetPages(pages: Int) {}
            override fun onGet509(index: Int) {}
            override fun onPageDownload(index: Int, contentLength: Long, receivedSize: Long, bytesRead: Int) {}
            override fun onPageSuccess(index: Int, finished: Int, downloaded: Int, total: Int) = onSuccess(index)
            override fun onPageFailure(index: Int, error: String, finished: Int, downloaded: Int, total: Int) {
                pageFailures += index
            }
            override fun onFinish(result: WorkerResult) = finish(result)
            private fun finish(outcome: WorkerResult) {
                result.finished = outcome.finished
                result.total = outcome.total
                result.reason = (outcome as? WorkerResult.Failed)?.reason
                result.complete = outcome is WorkerResult.Finished
                result.done.countDown()
            }
        }
        worker.onNetworkWaitEvent = { waitEvents += it }
        worker.start()
        return result
    }

    private fun hits(page: Int) = pageHits[page]?.get() ?: 0

    @Test
    fun allPagesLandOnDiskWithMarker() {
        val r = run()

        assertEquals(3, r.finished)
        assertEquals(3, r.total)
        assertEquals(3, dir.listFiles()!!.count { it.name.endsWith(".jpg") })
        assertEquals(ARCID, DownloadDirMarker.read(com.lanraragi.reader.storage.StorageFile(dir))?.arcid)
        assertEquals(null, r.reason)
    }

    @Test
    fun chapterFetch_runsOncePerRun() {
        val r = run()

        assertEquals(3, r.finished)
        com.lanraragi.reader.awaitUntil { chapterFetches.get() > 0 }
        assertEquals(1, chapterFetches.get())
    }

    @Test
    fun chapterFetchFailure_doesNotAffectTheDownload() {
        storeChapters = { throw IOException("metadata refused") }

        val r = run()

        assertEquals(3, r.finished)
        assertEquals(null, r.reason)
    }

    @Test
    fun chapterFetchThatNeverAnswers_doesNotDelayTheDownload() {
        storeChapters = { awaitCancellation() }

        val r = run()

        assertEquals(3, r.finished)
        assertEquals(3, dir.listFiles()!!.count { it.name.endsWith(".jpg") })
    }

    @Test
    fun noChapterFetch_whenThePageListIsRefused() {
        filesAnswer = { MockResponse().setResponseCode(404) }

        run()

        assertEquals(0, chapterFetches.get())
    }

    @Test
    fun unauthorized_abortsArchiveWithoutRetrying() {
        pageCount = 40
        pageAnswer = { _, _ -> MockResponse().setResponseCode(401) }

        val r = run()

        assertEquals(0, r.finished)
        assertEquals(DownloadFailureReason.AUTH, r.reason)
        // No page is asked twice, and the window stops claiming new pages.
        assertTrue(pageHits.values.all { it.get() == 1 })
        assertTrue("pages requested: ${pageHits.size}", pageHits.size < pageCount)
    }

    @Test
    fun serverError_isRetriedHonouringRetryAfter() {
        pageAnswer = { page, hit ->
            if (page == 2 && hit == 1) {
                // 502, not 503: OkHttp itself retries a 503 that carries Retry-After: 0.
                MockResponse().setResponseCode(502).setHeader("Retry-After", "0")
            } else {
                image()
            }
        }

        val r = run()

        assertEquals(3, r.finished)
        assertEquals(2, hits(2))
        assertEquals(null, r.reason)
    }

    @Test
    fun corruptBody_failsThatPageAfterTwoAttempts() {
        pageAnswer = { page, _ ->
            if (page == 3) MockResponse().setBody("<html>not an image</html>") else image()
        }

        val r = run()

        assertEquals(2, r.finished)
        assertEquals(2, hits(3))
        assertEquals(DownloadFailureReason.CORRUPT, r.reason)
    }

    @Test
    fun lowFreeSpace_abortsBeforeAnyPageRequest() {
        usable = LRRDownloadWorker.MIN_FREE_BYTES - 1

        val r = run()

        assertEquals(0, r.finished)
        assertEquals(DownloadFailureReason.NO_SPACE, r.reason)
        assertEquals(0, pageHits.size)
    }

    @Test
    fun lowFreeSpace_stillFinishesAnArchiveAlreadyOnDisk() {
        run()
        pageHits.clear()
        usable = 0

        val r = run()

        assertEquals(3, r.finished)
        assertEquals(null, r.reason)
        assertEquals(0, pageHits.size)
    }

    @Test
    fun pageListNotFound_failsWithNotFoundReason() {
        filesAnswer = { MockResponse().setResponseCode(404).setBody("""{"success":0,"error":"gone"}""") }

        val r = run()

        assertEquals(0, r.total)
        assertEquals(DownloadFailureReason.NOT_FOUND, r.reason)
        assertEquals(0, pageHits.size)
        // Permanent: asked once, no retry (audit 2026-10-06e REL-02).
        assertEquals(1, filesHitTimes.size)
    }

    @Test(timeout = 60_000)
    fun pageListServerError_isRetriedThenTheArchiveDownloads() {
        // A bare 503 (no Retry-After): OkHttp does not retry it itself.
        filesAnswer = { hit -> if (hit == 1) MockResponse().setResponseCode(503) else null }

        val r = run()

        assertEquals(3, r.finished)
        assertEquals(3, r.total)
        assertEquals(2, filesHitTimes.size)
        assertEquals(null, r.reason)
    }

    @Test(timeout = 60_000)
    fun pageListTooManyRequests_waitsForRetryAfter() {
        filesAnswer = { hit ->
            if (hit == 1) MockResponse().setResponseCode(429).setHeader("Retry-After", "2") else null
        }

        val r = run()

        assertEquals(3, r.finished)
        assertEquals(2, filesHitTimes.size)
        // The 1 s back-off (±20 %) would retry well before the 2 s asked for.
        val waited = filesHitTimes[1] - filesHitTimes[0]
        assertTrue("retried after $waited ms", waited >= 1_900)
    }

    @Test(timeout = 60_000)
    fun pageListServerError_failsOnceTheRetryBudgetIsSpent() {
        // 502 + Retry-After: 0 keeps the test fast; OkHttp leaves a 502 alone.
        filesAnswer = { MockResponse().setResponseCode(502).setHeader("Retry-After", "0") }

        val r = run()

        assertEquals(0, r.total)
        assertEquals(PageRetryPolicy.TRANSIENT_ATTEMPTS, filesHitTimes.size)
        assertEquals(DownloadFailureReason.SERVER, r.reason)
        assertEquals(0, pageHits.size)
    }

    @Test(timeout = 60_000)
    fun pageListMalformed_failsAtOnce() {
        filesAnswer = { MockResponse().setBody("""{"nope":1}""") }

        val r = run()

        assertEquals(0, r.total)
        assertEquals(1, filesHitTimes.size)
        assertEquals(DownloadFailureReason.UNKNOWN, r.reason)
    }

    /** On-disk file of 1-based page [n] (the worker's naming). */
    private fun pageFile(n: Int) = File(dir, "%04d.jpg".format(n))

    /** Audit 2026-10-06e P4-d: a page a reader marked as damaged is fetched again. */
    @Test(timeout = 60_000)
    fun markedPage_isFetchedAgainAndUnmarked() {
        run()
        pageHits.clear()
        assertTrue(DownloadPageRepair.mark(pageFile(2)))
        val hitsWhenCounted = AtomicInteger(-1)
        onSuccess = { index -> if (index == 1) hitsWhenCounted.set(hits(2)) }

        val r = run()

        assertEquals(3, r.finished)
        assertEquals("only the marked page is fetched again", mapOf(2 to 1), pageHits.mapValues { it.value.get() })
        assertEquals("counted only once it was fetched again", 1, hitsWhenCounted.get())
        assertFalse(DownloadPageRepair.isMarked(pageFile(2)))
        assertEquals(null, r.reason)
    }

    @Test(timeout = 60_000)
    fun pageMarkedAfterTheWindowSkippedIt_isRepairedBeforeTheFinish() {
        run()
        pageHits.clear()
        // The reader marks page 1 right after the window counted it as on disk.
        onSuccess = { index -> if (index == 0) DownloadPageRepair.mark(pageFile(1)) }

        val r = run()

        assertEquals(3, r.finished)
        assertEquals(1, hits(1))
        assertFalse(DownloadPageRepair.isMarked(pageFile(1)))
    }

    @Test(timeout = 60_000)
    fun markedPageWhoseRepairFails_noLongerCounts() {
        run()
        pageHits.clear()
        onSuccess = { index -> if (index == 0) DownloadPageRepair.mark(pageFile(1)) }
        pageAnswer = { _, _ -> MockResponse().setResponseCode(502).setHeader("Retry-After", "0") }

        val r = run()

        assertEquals(2, r.finished)
        assertEquals(PageRetryPolicy.TRANSIENT_ATTEMPTS, hits(1))
        assertEquals(DownloadFailureReason.SERVER, r.reason)
    }

    /**
     * Audit 2026-10-06f: a page marked before the run whose fetch fails in the
     * window was never counted. The repair step fetched it a second time and
     * then took it off the count again, so the finish reported one page too few.
     */
    @Test(timeout = 60_000)
    fun pageMarkedBeforeTheRunWhoseFetchFails_isTriedOnceAndCountedOnce() {
        run()
        pageHits.clear()
        assertTrue(DownloadPageRepair.mark(pageFile(2)))
        pageAnswer = { page, _ ->
            if (page == 2) MockResponse().setResponseCode(502).setHeader("Retry-After", "0") else image()
        }

        val r = run()

        assertEquals("the two good pages still count", 2, r.finished)
        assertEquals("no second round of retries", PageRetryPolicy.TRANSIENT_ATTEMPTS, hits(2))
        assertTrue("still marked for the next run", DownloadPageRepair.isMarked(pageFile(2)))
        assertEquals(DownloadFailureReason.SERVER, r.reason)
    }

    // ── A network outage pauses the run; only its budget fails it (audit 2026-12-18 T-02) ──

    private fun deadOnTheWire() = MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AT_START)

    /**
     * The link drops right after the first page landed: the other pages'
     * requests are held until then and die on the wire while it is down.
     */
    private fun cutTheNetworkAfterTheFirstPage() {
        val cut = CountDownLatch(1)
        onSuccess = {
            if (cut.count == 1L) {
                network.value = false
                cut.countDown()
            }
        }
        pageAnswer = { page, _ ->
            if (page == 1) {
                image()
            } else {
                cut.await(10, TimeUnit.SECONDS)
                if (network.value) image() else deadOnTheWire()
            }
        }
    }

    @Test(timeout = 60_000)
    fun networkLossMidDownload_pausesTheRun_andItFinishesOnceTheNetworkIsBack() {
        cutTheNetworkAfterTheFirstPage()

        val r = start()
        awaitUntil(message = "the worker never reported that it waits") { waitEvents.isNotEmpty() }
        network.value = true

        assertTrue("worker never finished", r.done.await(30, TimeUnit.SECONDS))
        assertEquals("every page landed after the outage", 3, r.finished)
        assertEquals(null, r.reason)
        assertTrue("no page was given up on: $pageFailures", pageFailures.isEmpty())
        assertEquals(
            listOf(LRRDownloadWorker.NetworkWaitEvent.WAITING, LRRDownloadWorker.NetworkWaitEvent.RESUMED),
            waitEvents.toList(),
        )
        assertEquals("the page that had landed is not fetched again", 1, hits(1))
    }

    @Test(timeout = 60_000)
    fun networkStillDownAfterTheBudget_failsTheRunAsANetworkTimeout() {
        waitBudgetMillis = 300
        cutTheNetworkAfterTheFirstPage()

        val r = start()

        assertTrue("the wait never timed out", r.done.await(15, TimeUnit.SECONDS))
        assertEquals("only the page before the outage counts", 1, r.finished)
        assertEquals(3, r.total)
        assertEquals(DownloadFailureReason.NETWORK, r.reason)
        assertEquals(setOf(1, 2), pageFailures.toSet())
        // One time-out for the run, however many pages were waiting; never a resume.
        assertEquals(
            listOf(LRRDownloadWorker.NetworkWaitEvent.WAITING, LRRDownloadWorker.NetworkWaitEvent.TIMED_OUT),
            waitEvents.toList(),
        )
    }

    @Test(timeout = 60_000)
    fun networkDownAtThePageList_waitsThenDownloadsTheArchive() {
        network.value = false
        filesAnswer = { if (network.value) null else deadOnTheWire() }

        val r = start()
        awaitUntil(message = "the worker never reported that it waits") { waitEvents.isNotEmpty() }
        network.value = true

        assertTrue("worker never finished", r.done.await(30, TimeUnit.SECONDS))
        assertEquals(3, r.finished)
        assertEquals(null, r.reason)
        assertTrue("nothing was reported as failed: $pageFailures", pageFailures.isEmpty())
        assertEquals("the list is asked again after the outage", 2, filesHitTimes.size)
    }

    /**
     * A link that flaps must not spin the fail-wait-resume loop: after the
     * network is back the worker settles for the backoff before it asks
     * again. The worker runs on Dispatchers.IO, so this is real time; the
     * bound is one-sided (a delay never ends early), which keeps it exact.
     */
    @Test(timeout = 60_000)
    fun afterTheNetworkReturns_theWorkerSettlesForTheBackoffBeforeItAsksAgain() {
        resumeBackoffMillis = 1_200
        network.value = false
        val askedAgainAt = java.util.concurrent.atomic.AtomicLong()
        filesAnswer = {
            if (network.value) {
                askedAgainAt.compareAndSet(0L, System.nanoTime())
                null
            } else {
                deadOnTheWire()
            }
        }

        val r = start()
        awaitUntil(message = "the worker never reported that it waits") { waitEvents.isNotEmpty() }
        val networkBackAt = System.nanoTime()
        network.value = true

        assertTrue("worker never finished", r.done.await(30, TimeUnit.SECONDS))
        assertEquals(null, r.reason)
        val settledMillis = TimeUnit.NANOSECONDS.toMillis(askedAgainAt.get() - networkBackAt)
        assertTrue("asked again after ${settledMillis} ms, before the 1200 ms backoff was over", settledMillis >= 1_200)
    }

    /** What the app itself gives a worker: the user's "give up after" setting, and a one second settle. */
    @Test
    fun theProductionEnv_takesTheWaitBudgetFromTheUsersSetting() {
        val env = LRRDownloadWorker.Env.Production
        try {
            // The values of the setting's list, as the preference screen stores them.
            Settings.putString("network_resume_timeout", "15")
            assertEquals(15 * 60_000L, env.networkWaitBudget().totalBudgetMillis)
            Settings.putString("network_resume_timeout", "1")
            assertEquals(60_000L, env.networkWaitBudget().totalBudgetMillis)
            // "Never": the wait has no end.
            Settings.putString("network_resume_timeout", "0")
            assertEquals(Long.MAX_VALUE, env.networkWaitBudget().totalBudgetMillis)
        } finally {
            Settings.putString("network_resume_timeout", null)
        }
        assertEquals("untouched, the setting is five minutes", 5 * 60_000L, env.networkWaitBudget().totalBudgetMillis)
        assertEquals(1_000L, env.networkResumeBackoffMillis)
    }

    @Test(timeout = 60_000)
    fun networkDownAtThePageList_pastTheBudget_failsWithTheNetworkReason() {
        waitBudgetMillis = 300
        network.value = false
        filesAnswer = { deadOnTheWire() }

        val r = start()

        assertTrue("the wait never timed out", r.done.await(15, TimeUnit.SECONDS))
        assertEquals(0, r.total)
        assertEquals(DownloadFailureReason.NETWORK, r.reason)
        assertEquals(
            listOf(LRRDownloadWorker.NetworkWaitEvent.WAITING, LRRDownloadWorker.NetworkWaitEvent.TIMED_OUT),
            waitEvents.toList(),
        )
        assertEquals("no page is asked for without a list", 0, pageHits.size)
    }

    // ── The page list is unreachable but the archive is already on disk (audit 2026-12-18 L-G7) ──

    /**
     * A finished download that is queued again while its server cannot be
     * reached (the WAN address of a LAN server, or no network at all) must
     * stay finished: its pages are all here.
     */
    @Test(timeout = 60_000)
    fun unreachablePageList_withTheArchiveCompleteOnDisk_finishesWithoutWaitingOrFailing() {
        run()
        pageHits.clear()
        knownPagecount = 3
        network.value = false
        filesAnswer = { deadOnTheWire() }

        val r = run()

        assertTrue("reported as finished", r.complete)
        assertEquals(3, r.total)
        assertEquals("no page is fetched", 0, pageHits.size)
        assertTrue("it does not wait for the network either: $waitEvents", waitEvents.isEmpty())
    }

    @Test(timeout = 60_000)
    fun unreachablePageList_withAPageMissingOnDisk_stillFails() {
        run()
        knownPagecount = 3
        assertTrue(pageFile(2).delete())
        filesAnswer = { MockResponse().setResponseCode(404) }

        val r = run()

        assertFalse(r.complete)
        assertEquals(DownloadFailureReason.NOT_FOUND, r.reason)
    }

    // ── Cancel (audit 2026-12-18 L-G7) ──

    /**
     * A stopped download must stop transferring at once. Coroutine
     * cancellation cannot interrupt a blocked socket read, so cancel() severs
     * the in-flight calls; without that this page would sit on its stalled
     * connection until the server gave up.
     */
    @Test(timeout = 60_000)
    fun cancel_cutsAStalledPageTransferAtOnce_andLeavesNoPartOfItOnDisk() {
        pageCount = 1
        // 1 KiB arrives, then the body stalls for longer than the cancel may take.
        pageAnswer = { _, _ ->
            image().apply { throttleBody(1024, 4_500, TimeUnit.MILLISECONDS) }
        }
        fun partFiles() = dir.listFiles().orEmpty().filter { it.name.endsWith(".tmp") }

        val r = start()
        awaitUntil(message = "the page transfer never started") { partFiles().isNotEmpty() }
        worker.cancel()

        awaitUntil(timeoutMs = 3_000, message = "the stalled transfer outlived the cancel") { partFiles().isEmpty() }
        assertFalse("no page file from a cut transfer", pageFile(1).exists())
        assertEquals("a cancelled worker reports no finish", 1L, r.done.count)
    }

    private companion object {
        val ARCID = "a".repeat(40)
    }
}
