package com.lanraragi.reader.download

import com.lanraragi.reader.installActiveServer
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.containedTestScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import java.lang.ref.WeakReference
import com.lanraragi.reader.dao.DownloadFailureReason
import com.lanraragi.reader.dao.DownloadState

/**
 * Unit tests for [DownloadScheduler] -- worker scheduling, state machine,
 * and event dispatch.
 *
 * Uses Robolectric for Android Context + an in-memory Room database so
 * [DownloadRepository.persistInfo] can write through to a real DB.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class DownloadSchedulerTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var testScope: CoroutineScope
    private lateinit var repo: DownloadRepository
    private lateinit var eventBus: DownloadEventBus
    private lateinit var speedTracker: DownloadSpeedTracker
    private lateinit var progressTracker: DownloadProgressTracker
    private lateinit var scheduler: DownloadScheduler
    private val tankOf = HashMap<String, String>()

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Settings.initialize(context)
        ServiceRegistry.initializeForTest(CoroutineModule())

        // Handler-bearing scope: see containedTestScope's KDoc (defensive
        // convergence — a fake-reaching coroutine must not poison the suite).
        testScope = containedTestScope()

        SecureCredentialStore.initialize(context)
        SecureCredentialStore.initializeForTesting(context.getSharedPreferences("lrr_auth_scheduler_test", Context.MODE_PRIVATE))

        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

        installActiveServer("http://localhost:3000")

        ShadowLooper.idleMainLooper()

        // Create real collaborators
        repo = DownloadRepository(context, testScope, Dispatchers.Unconfined)
        eventBus = DownloadEventBus()

        progressTracker = DownloadProgressTracker()
        speedTracker = DownloadSpeedTracker(object : DownloadSpeedTracker.Callback {
            override fun getActiveTasks(): List<DownloadInfo> {
                return scheduler.activeTasks.toList()
            }

            override fun getDownloadListener(): DownloadListener? {
                return eventBus.getDownloadListener()
            }

            override fun tankIdFor(arcid: String): String? = tankOf[arcid]
        }, progressTracker)

        scheduler = DownloadScheduler(
            context, testScope, repo, eventBus, speedTracker, progressTracker,
            workerFactory = { context, info -> LRRDownloadWorker(context, info) },
        )

        // Initialize repo collections so getInfoListForLabel works
        repo.publishLoadedData(
            DownloadRepository.LoadedDownloadData(
                labels = emptyList(),
                extraSavedLabels = emptyList(),
                labelStrings = emptySet(),
                allInfoList = emptyList(),
                labelToInfoList = mapOf(null as String? to mutableListOf())
            )
        )
    }

    @After
    fun tearDown() {
        testScope.cancel()
        ShadowLooper.idleMainLooper()
        db.close()
        SecureCredentialStore.clear()
        DownloadResumeBanner.clear()
    }

    // ═══════════════════════════════════════════════════════════
    // Helpers
    // ═══════════════════════════════════════════════════════════

    private fun makeInfo(gid: Long, label: String? = null): DownloadInfo {
        val info = DownloadInfo().apply {
            arcid = "token_$gid"
            title = "Test Gallery $gid"
            this.label = label
            state = DownloadState.WAIT
            time = System.currentTimeMillis() - gid // ensure distinct times
        }
        // Add to repo so getDownloadInfo works
        repo.addInfo(info)
        return info
    }

    // ═══════════════════════════════════════════════════════════
    // Tests
    // ═══════════════════════════════════════════════════════════

    @Test
    fun isIdle_initiallyTrue() {
        assertTrue("Scheduler should be idle initially", scheduler.isIdle)
    }

    @Test
    fun waitList_addAndStop() {
        val info = makeInfo(1L)
        scheduler.waitList.add(info)

        assertFalse("Scheduler should not be idle with wait list entry", scheduler.isIdle)

        val stopped = scheduler.stopDownload("token_1")
        assertNotNull("stopDownload should return the stopped info", stopped)
        assertEquals(DownloadState.NONE, stopped!!.state)
        assertTrue("Wait list should be empty after stop", scheduler.waitList.isEmpty())
        assertTrue("Scheduler should be idle after stop", scheduler.isIdle)
    }

    @Test
    fun stopAllDownload_clearsWaitList() {
        makeInfo(1L).also { scheduler.waitList.add(it) }
        makeInfo(2L).also { scheduler.waitList.add(it) }
        makeInfo(3L).also { scheduler.waitList.add(it) }

        assertEquals(3, scheduler.waitList.size)

        scheduler.stopAllDownload()

        assertTrue("Wait list should be empty after stopAll", scheduler.waitList.isEmpty())
        assertTrue("Scheduler should be idle after stopAll", scheduler.isIdle)
    }

    @Test
    fun stopDownload_nonExistentReturnsNull() {
        val result = scheduler.stopDownload("nonexistent")
        assertNull("Stopping a non-existent arcid should return null", result)
    }

    @Test
    fun stopRangeDownload_stopsMultiple() {
        for (i in 1L..5L) {
            makeInfo(i).also { scheduler.waitList.add(it) }
        }
        assertEquals(5, scheduler.waitList.size)

        val arcidList = listOf("token_2", "token_4")
        scheduler.stopRangeDownload(arcidList)

        assertEquals(3, scheduler.waitList.size)
        val remainingArcids = scheduler.waitList.map { it.arcid }.toSet()
        assertTrue("Should still have token_1", "token_1" in remainingArcids)
        assertTrue("Should still have token_3", "token_3" in remainingArcids)
        assertTrue("Should still have token_5", "token_5" in remainingArcids)
    }

    @Test
    fun ensureDownload_promotesWaitToActive() {
        val info = makeInfo(1L)
        scheduler.waitList.add(info)

        scheduler.ensureDownload()

        // Assert BEFORE idleMainLooper: ensureDownload synchronously adds to
        // activeTasks and starts the worker. In Robolectric, the worker may
        // fail immediately on Dispatchers.IO (no real server), posting an
        // OnFinish event to the main handler. Draining the looper would
        // dispatch that event and remove the info from activeTasks.
        assertTrue("Wait list should be empty after ensure", scheduler.waitList.isEmpty())
        assertEquals("Active tasks should have 1 entry", 1, scheduler.activeTasks.size)
        assertEquals(info, scheduler.activeTasks[0])
        assertEquals(DownloadState.DOWNLOAD, info.state)
        assertTrue("Active workers should contain the info", scheduler.activeWorkers.containsKey(info))
    }

    @Test
    fun ensureDownload_respectsConcurrencyLimit() {
        // Default concurrency limit is 1 (from DownloadSettings default).
        // Add 5 items to wait list
        for (i in 1L..5L) {
            makeInfo(i).also { scheduler.waitList.add(it) }
        }

        scheduler.ensureDownload()
        // Assert before draining looper — see ensureDownload_promotesWaitToActive comment.

        // With default concurrency of 1, only 1 should be active
        val maxConcurrent = com.lanraragi.reader.settings.DownloadSettings.getConcurrentDownloads()
        assertEquals(
            "Active tasks should equal concurrency limit",
            maxConcurrent,
            scheduler.activeTasks.size
        )
        assertEquals(
            "Remaining wait list should be 5 minus active",
            5 - maxConcurrent,
            scheduler.waitList.size
        )
    }

    @Test
    fun stopCurrentDownload_stopsAllActive() {
        val info = makeInfo(1L)
        scheduler.waitList.add(info)
        scheduler.ensureDownload()
        // Assert before draining looper — see ensureDownload_promotesWaitToActive comment.

        assertFalse("Should not be idle with active task", scheduler.isIdle)

        scheduler.stopCurrentDownload()

        assertTrue("Active tasks should be empty after stopCurrent", scheduler.activeTasks.isEmpty())
        assertTrue("Active workers should be empty after stopCurrent", scheduler.activeWorkers.isEmpty())
    }

    @Test
    fun eventsFromAWorkerThatIsNoLongerActive_areDropped() {
        val info = makeInfo(7L)
        val stale = LRRDownloadWorker(context, info)
        val current = LRRDownloadWorker(context, info)
        scheduler.activeTasks.add(info)
        scheduler.activeWorkers[info] = current
        info.state = DownloadState.DOWNLOAD

        scheduler.PerTaskListener(info, stale).onFinish(WorkerResult.of(10, 10, 10, null))
        scheduler.PerTaskListener(info, stale).onGetPages(99)
        ShadowLooper.idleMainLooper()

        assertEquals(DownloadState.DOWNLOAD, info.state)
        assertTrue(info in scheduler.activeTasks)
        assertNotEquals(99, info.pagecount)

        scheduler.PerTaskListener(info, current).onGetPages(42)
        ShadowLooper.idleMainLooper()
        assertEquals(42, info.pagecount)
    }

    @Test
    fun dispatchEvent_onFinish_removesFromActive() {
        val info = makeInfo(1L)
        // Manually add to activeTasks to simulate an in-progress download
        scheduler.activeTasks.add(info)
        info.state = DownloadState.DOWNLOAD

        // Dispatch an OnFinish event where all pages succeeded
        scheduler.dispatchEvent(
            DownloadScheduler.DownloadEvent.OnFinish(info, WorkerResult.of(10, 10, 10, null))
        )
        ShadowLooper.idleMainLooper()

        assertTrue("Active tasks should be empty after OnFinish", scheduler.activeTasks.isEmpty())
        assertFalse("Active workers should not contain the info", scheduler.activeWorkers.containsKey(info))
        assertEquals("State should be FINISH when legacy == 0", DownloadState.FINISH, info.state)
        assertEquals(0, info.legacy)
        // W35-3a: tracker entry is cleared after finish (progress no longer live).
        assertNull(
            "Progress tracker should not retain finished arcid",
            progressTracker.snapshot(info.arcid)
        )
    }

    @Test
    fun dispatchEvent_onFinish_zeroPages_marksFailedNotFinish() {
        val info = makeInfo(5L)
        scheduler.activeTasks.add(info)
        info.state = DownloadState.DOWNLOAD

        // Extract failure / offline-at-start reports onFinish(0, 0, 0).
        scheduler.dispatchEvent(
            DownloadScheduler.DownloadEvent.OnFinish(info, WorkerResult.of(0, 0, 0, null))
        )
        ShadowLooper.idleMainLooper()

        assertEquals(
            "Zero-page finish must be FAILED, not FINISH",
            DownloadState.FAILED,
            info.state
        )
    }

    @Test
    fun dispatchEvent_onFinish_partial_marksFailed() {
        val info = makeInfo(6L)
        scheduler.activeTasks.add(info)
        info.state = DownloadState.DOWNLOAD

        scheduler.dispatchEvent(
            DownloadScheduler.DownloadEvent.OnFinish(info, WorkerResult.of(8, 8, 10, null))
        )
        ShadowLooper.idleMainLooper()

        assertEquals(DownloadState.FAILED, info.state)
        assertEquals(2, info.legacy)
    }

    @Test
    fun dispatchEvent_onFinish_failed_keepsWorkerReason() {
        // Audit C21: the reason travels with OnFinish onto the row for the card/notification.
        val info = makeInfo(7L)
        scheduler.activeTasks.add(info)
        info.state = DownloadState.DOWNLOAD

        scheduler.dispatchEvent(
            DownloadScheduler.DownloadEvent.OnFinish(info, WorkerResult.of(3, 3, 10, DownloadFailureReason.NO_SPACE))
        )
        ShadowLooper.idleMainLooper()

        assertEquals(DownloadState.FAILED, info.state)
        assertEquals(DownloadFailureReason.NO_SPACE, info.failureReason)
    }

    @Test
    fun dispatchEvent_onFinish_success_clearsReason() {
        // A page that failed once and then succeeded leaves no reason behind.
        val info = makeInfo(8L)
        info.failureReason = DownloadFailureReason.AUTH
        scheduler.activeTasks.add(info)
        info.state = DownloadState.DOWNLOAD

        scheduler.dispatchEvent(
            DownloadScheduler.DownloadEvent.OnFinish(info, WorkerResult.of(10, 10, 10, DownloadFailureReason.SERVER))
        )
        ShadowLooper.idleMainLooper()

        assertEquals(DownloadState.FINISH, info.state)
        assertNull(info.failureReason)
    }

    @Test
    fun dispatchEvent_onFinish_noSpace_pausesWholeQueueForStorageBanner() {
        // Audit C21: a full disk pauses everything resumably instead of failing
        // each queued download in turn, and offers one "Resume".
        DownloadResumeBanner.clear()
        val failed = makeInfo(9L)
        scheduler.activeTasks.add(failed)
        failed.state = DownloadState.DOWNLOAD
        val waiting = makeInfo(10L)
        scheduler.waitList.add(waiting)

        scheduler.dispatchEvent(
            DownloadScheduler.DownloadEvent.OnFinish(failed, WorkerResult.of(2, 2, 10, DownloadFailureReason.NO_SPACE))
        )
        ShadowLooper.idleMainLooper()

        assertEquals(DownloadState.FAILED, failed.state)
        assertEquals(DownloadState.NONE, waiting.state)
        assertTrue(scheduler.waitList.isEmpty())
        assertTrue(scheduler.activeTasks.isEmpty())
        val snapshot = DownloadResumeBanner.consume()
        assertTrue("snapshot $snapshot", snapshot is DownloadResumeBanner.Snapshot.StorageFull)
        assertEquals(
            setOf(failed.arcid, waiting.arcid),
            (snapshot as DownloadResumeBanner.Snapshot.StorageFull).arcids.toSet()
        )
    }

    @Test
    fun dispatchEvent_onGetPages_updatesProgressTracker() {
        val info = makeInfo(2L)
        scheduler.activeTasks.add(info)
        info.state = DownloadState.DOWNLOAD

        scheduler.dispatchEvent(
            DownloadScheduler.DownloadEvent.OnGetPages(taskInfo = info, pages = 42)
        )
        ShadowLooper.idleMainLooper()

        assertEquals(42, progressTracker.snapshot(info.arcid)?.total)
    }

    @Test
    fun dispatchEvent_onPageSuccess_mirrorsProgressIntoTracker() {
        val info = makeInfo(3L)
        scheduler.activeTasks.add(info)
        info.state = DownloadState.DOWNLOAD

        scheduler.dispatchEvent(
            DownloadScheduler.DownloadEvent.OnPageSuccess(
                taskInfo = info, index = 0, finished = 5, downloaded = 5, total = 10
            )
        )
        ShadowLooper.idleMainLooper()

        val snap = progressTracker.snapshot(info.arcid)!!
        assertEquals(5, snap.finished)
        assertEquals(5, snap.downloaded)
        assertEquals(10, snap.total)
    }

    @Test
    fun dispatchEvent_onPageSuccess_republishesPartialExcludingDonePage() {
        val info = makeInfo(8L)
        scheduler.activeTasks.add(info)
        info.state = DownloadState.DOWNLOAD

        // Two pages in flight; page 0 completes.
        speedTracker.onDownload(info.arcid, 0, 1000L, 1000L, 1000)
        speedTracker.onDownload(info.arcid, 1, 2000L, 500L, 500)

        scheduler.dispatchEvent(
            DownloadScheduler.DownloadEvent.OnPageSuccess(
                taskInfo = info, index = 0, finished = 1, downloaded = 1, total = 10
            )
        )
        ShadowLooper.idleMainLooper()

        val snap = progressTracker.snapshot(info.arcid)!!
        assertEquals(1, snap.finished)
        // onDone dropped page 0 before the update → only page 1's 500/2000 remains.
        assertEquals(0.25f, snap.partialPages, 0.0001f)
    }

    /** Speed ticks follow activeTasks: stopping the last active download stops (and clears) the tracker. */
    @Test
    fun stoppingTheLastActiveDownload_stopsSpeedTracking() {
        val info = makeInfo(9L)
        info.state = DownloadState.DOWNLOAD
        scheduler.activeTasks.add(info)
        speedTracker.start()
        speedTracker.onDownload(info.arcid, 0, 1000L, 500L, 500)

        scheduler.stopDownload(info.arcid)

        assertEquals("the stopped tracker dropped its in-flight bytes", 0f, speedTracker.partialFor(info.arcid), 0f)
    }

    /**
     * Chained short downloads (a tank's chapters): finishing one while the
     * next waits must not stop and restart speed tracking, or the bytes are
     * dropped and no tick ever lands (owner's report 2026-12-06: 0 B/S).
     */
    @Test
    fun finishingADownloadWithTheNextQueued_keepsSpeedTracking() {
        val first = makeInfo(20L)
        val next = makeInfo(21L)
        tankOf[first.arcid] = "TANK_1"
        tankOf[next.arcid] = "TANK_1"
        first.state = DownloadState.DOWNLOAD
        scheduler.activeTasks.add(first)
        scheduler.waitList.add(next)
        speedTracker.start()
        speedTracker.onDownload(first.arcid, 0, 1000L, 1000L, 1000)

        scheduler.dispatchEvent(
            DownloadScheduler.DownloadEvent.OnFinish(first, WorkerResult.of(1, 1, 1, null))
        )
        speedTracker.run()

        assertEquals(500L, progressTracker.snapshot("TANK_1")!!.speed)
    }

    @Test
    fun stopDownload_clearsProgressTrackerEntry() {
        val info = makeInfo(4L)
        scheduler.waitList.add(info)
        progressTracker.update(info.arcid, speed = 123L)

        scheduler.stopDownload(info.arcid)

        assertNull(
            "Progress tracker entry should be cleared on stop",
            progressTracker.snapshot(info.arcid)
        )
    }

    @Test
    fun stopDownload_clearsNetworkPauseBanner() {
        val info = makeInfo(7L)
        scheduler.activeTasks.add(info)
        info.state = DownloadState.DOWNLOAD
        // Simulate a network pause having recorded this arcid.
        DownloadResumeBanner.mark(info.arcid, DownloadResumeBanner.Reason.PAUSED)

        scheduler.stopDownload(info.arcid)

        assertEquals(
            "Stopping a paused download must clear its network-pause banner entry",
            DownloadResumeBanner.Snapshot.None,
            DownloadResumeBanner.consume()
        )
    }
}
