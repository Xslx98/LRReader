package com.lanraragi.reader.download

import android.app.Notification
import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.dao.DownloadFailureReason
import com.lanraragi.reader.dao.DownloadState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import java.time.Duration

/**
 * Network loss pauses a download instead of failing it (docs/rules/download.md,
 * audit 2026-12-18 T-02), through the whole engine: a real worker loses its
 * server, the scheduler turns that into the paused state and the resume
 * banner, and the foreground service lets go of the wake lock and says so in
 * its notification. Only the wait budget running out fails the download.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class DownloadNetworkLossTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var env: SteeredWorkerEnv
    private lateinit var server: FakeArchiveServer
    private lateinit var fixture: DownloadEngineFixture
    private lateinit var controller: ServiceController<DownloadService>

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        env = SteeredWorkerEnv(tmp.root)
        server = FakeArchiveServer(pageCount = 3)
        fixture = DownloadEngineFixture(context, env)
        DownloadResumeBanner.clear()
        DownloadService.clear()
        controller = Robolectric.buildService(DownloadService::class.java).create()
    }

    private var destroyed = false

    /** What the system does with a service once it has stopped itself. */
    private fun destroyService() {
        if (!destroyed) controller.destroy()
        destroyed = true
    }

    @After
    fun tearDown() {
        destroyService()
        fixture.close()
        server.shutdown()
        DownloadService.clear()
    }

    private fun state() = fixture.manager.getDownloadState(ARCID)

    private fun storedRow() = runBlocking { fixture.dbRepo.getAllDownloadInfo() }.single { it.arcid == ARCID }

    /** The state in Room as the screens read it (the row loader would reset a running state). */
    private fun storedState() = runBlocking { fixture.dbRepo.observeDownloadStates().first() }[ARCID]

    private fun foregroundText(): String? {
        // The service batches notification updates for two seconds.
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))
        return shadowOf(controller.get()).lastForegroundNotification
            ?.extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString()
    }

    /** Starts the download while the device has no network. */
    private fun startOffline() {
        server.offline = true
        env.network.value = false
        env.serve(server.baseUrl)
        fixture.start(ARCID)
    }

    @Test(timeout = 60_000)
    fun networkLoss_pausesTheDownloadAndTheService_thenItResumesAndFinishes() {
        val wakeLock = ShadowPowerManager.getLatestWakeLock()
        assertTrue("held while a session is up", wakeLock.isHeld)

        startOffline()

        // The service is told: nothing can download, so it lets the CPU sleep.
        awaitUntil(message = "the service never released the wake lock for the network wait") { !wakeLock.isHeld }
        assertEquals("paused, not failed", DownloadState.DOWNLOAD, state())
        assertEquals(DownloadState.DOWNLOAD, storedState())
        assertEquals(context.getString(R.string.download_waiting_for_network), foregroundText())
        assertEquals(DownloadResumeBanner.Snapshot.Paused(1), DownloadResumeBanner.consume())

        server.offline = false
        env.network.value = true

        awaitUntil(timeoutMs = 30_000, message = "the download never finished after the network returned") {
            state() == DownloadState.FINISH
        }
        assertEquals(listOf(1, 2, 3), server.servedPages.sorted())
        assertEquals(3, env.dirOf(ARCID).listFiles().orEmpty().count { it.name.endsWith(".jpg") })
        assertEquals(DownloadState.FINISH, storedRow().state)
        assertEquals("a resumed download is no longer offered back", DownloadResumeBanner.Snapshot.None, DownloadResumeBanner.consume())
    }

    @Test(timeout = 60_000)
    fun networkStillDownAfterTheBudget_failsTheDownloadAndOffersItBack() {
        env.waitBudgetMillis = 300
        val service = shadowOf(controller.get())
        val wakeLock = ShadowPowerManager.getLatestWakeLock()

        startOffline()
        // Nothing of the wait has reached the main thread yet: the session is still up.
        assertFalse(service.isStoppedBySelf)

        awaitUntil(timeoutMs = 15_000, message = "the wait never timed out") { state() == DownloadState.FAILED }
        val row = storedRow()
        assertEquals(DownloadState.FAILED, row.state)
        assertEquals(DownloadFailureReason.NETWORK, row.failureReason)
        assertFalse("nothing was fetched", server.servedLists.isNotEmpty())
        assertEquals(
            DownloadResumeBanner.Snapshot.TimedOut(listOf(ARCID), 1),
            DownloadResumeBanner.consume(),
        )
        // Nothing is left to download: the service ends its session (the system
        // takes a stopped service out of the foreground), and its end lets go
        // of the CPU and the Wi-Fi radio.
        awaitUntil(message = "the service kept running after the timeout") { service.isStoppedBySelf }
        destroyService()
        assertFalse("the CPU lock outlived the session", wakeLock.isHeld)
        val wifi = context.getSystemService(Context.WIFI_SERVICE) as android.net.wifi.WifiManager
        assertEquals("the Wi-Fi lock outlived the session", 0, shadowOf(wifi).activeLockCount)
    }

    private companion object {
        // A real archive id: the API refuses anything else before it sends a request.
        val ARCID = "c".repeat(40)
    }
}
