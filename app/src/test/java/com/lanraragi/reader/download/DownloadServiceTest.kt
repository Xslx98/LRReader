package com.lanraragi.reader.download

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Bundle
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.dao.DownloadState
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.security.AppLockCredentials
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.settings.DownloadSettings
import com.lanraragi.reader.settings.SecuritySettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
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
 * [DownloadService] on a real [DownloadManager] ([DownloadEngineFixture]):
 * its command handling (audit 2026-10-04 C08/C09: a command that throws does
 * not stall the queue, and the service stops itself only with the startId of
 * the last handled command), what every intent action does to the downloads,
 * the Android 15 foreground time limit, and what its notifications show.
 * The workers are real but held before their first request, so a started
 * download stays DOWNLOAD and the ones behind it WAIT.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class DownloadServiceTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var env: SteeredWorkerEnv
    private lateinit var fixture: DownloadEngineFixture
    private var controller: ServiceController<DownloadService>? = null

    private val manager get() = fixture.manager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        DownloadService.clear()
        newEngine()
    }

    @After
    fun tearDown() {
        closeEngine()
        DownloadService.clear()
    }

    private fun newEngine() {
        env = SteeredWorkerEnv(tmp.newFolder())
        fixture = DownloadEngineFixture(context, env)
    }

    private fun closeEngine() {
        controller?.destroy()
        controller = null
        fixture.close()
    }

    /** The service, created over the manager as it is now: rows are seeded before this. */
    private fun createService(): ServiceController<DownloadService> =
        Robolectric.buildService(DownloadService::class.java).create().also { controller = it }

    private fun intent(action: String) = Intent(context, DownloadService::class.java).setAction(action)

    private fun state(arcid: String) = manager.getDownloadState(arcid)

    private fun states() = manager.allDownloadInfoList.associate { it.arcid to it.state }

    /** The service batches notification updates for two seconds. */
    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(3))

    private fun foreground(service: DownloadService): Notification {
        settle()
        return shadowOf(service).lastForegroundNotification
    }

    private fun title(n: Notification) = n.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()

    private fun text(n: Notification) = n.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()

    @Test
    fun throwingCommand_doesNotStallLaterCommands() {
        val c = createService()
        // An ACTION_START whose archive extra is not an Archive throws inside
        // handleIntent (ClassCastException). It used to end the command loop.
        val bad = intent(DownloadService.ACTION_START)
            .putExtra(DownloadService.KEY_ARCHIVE, Bundle())
        c.withIntent(bad).startCommand(0, 1)
        c.withIntent(intent(DownloadService.ACTION_STOP_ALL)).startCommand(0, 2)

        val shadow = shadowOf(c.get())
        awaitUntil(message = "service never stopped after the second command") {
            shadow.stopSelfResultId == 2
        }
        assertTrue(shadow.isStoppedBySelf)
    }

    @Test
    fun stopsOnlyWithTheLastHandledStartId() {
        val c = createService()
        c.withIntent(intent(DownloadService.ACTION_STOP_ALL)).startCommand(0, 1)
        c.withIntent(intent(DownloadService.ACTION_CLEAR)).startCommand(0, 2)
        c.withIntent(intent(DownloadService.ACTION_STOP_ALL)).startCommand(0, 3)

        val shadow = shadowOf(c.get())
        awaitUntil { shadow.stopSelfResultId == 3 }
        // A plain stopSelf() would destroy the service whatever is still queued.
        assertEquals(0, shadow.stopSelfId)
    }

    /** A batch queued directly (DownloadRequests.enqueueBatch) keeps the service up while it runs. */
    @Test
    fun attach_keepsTheServiceWhileTheManagerIsBusy() {
        val c = createService()
        fixture.start("attach_running", "attach_queued")

        c.withIntent(intent(DownloadService.ACTION_ATTACH)).startCommand(0, 1)
        // A second command with a visible effect: once it shows, the attach before it was handled.
        c.withIntent(intent(DownloadService.ACTION_STOP).putExtra(DownloadService.KEY_ARCID, "attach_queued"))
            .startCommand(0, 2)

        awaitUntil(message = "the commands were never handled") { state("attach_queued") == DownloadState.NONE }
        assertEquals(DownloadState.DOWNLOAD, state("attach_running"))
        assertFalse("busy manager: no self-stop", shadowOf(c.get()).isStoppedBySelf)
    }

    // ── Every intent action (audit 2026-12-18 L-G4) ──

    /**
     * One intent action: [arrange] the downloads before the service exists,
     * [prepare] the running service, send [intent], wait for [effect] and
     * then check [verify].
     */
    private inner class ActionCase(
        val action: String,
        val arrange: () -> Unit = {},
        val prepare: (DownloadService) -> Unit = {},
        val intent: () -> Intent = { intent(action) },
        val effect: (DownloadService) -> Boolean,
        val verify: (DownloadService) -> Unit = {},
    )

    private fun arcids(vararg ids: String) = ArrayList(ids.toList())

    private fun stoppedItself(service: DownloadService) = shadowOf(service).stopSelfResultId == 1

    private val actionCases = listOf(
        ActionCase(
            DownloadService.ACTION_START,
            arrange = { manager.addLabel("Shelf") },
            intent = {
                intent(DownloadService.ACTION_START)
                    .putExtra(DownloadService.KEY_ARCHIVE, downloadRow("new", title = "New Book").toArchive())
                    .putExtra(DownloadService.KEY_LABEL, "Shelf")
            },
            effect = { state("new") == DownloadState.DOWNLOAD },
            verify = {
                assertEquals("Shelf", manager.getDownloadInfo("new")!!.label)
                assertEquals(listOf("new"), env.built)
            },
        ),
        ActionCase(
            DownloadService.ACTION_START_RANGE,
            arrange = {
                fixture.seedRows(downloadRow("a"), downloadRow("b", DownloadState.FAILED), downloadRow("c"))
            },
            intent = {
                intent(DownloadService.ACTION_START_RANGE).putExtra(DownloadService.KEY_ARCID_LIST, arcids("a", "b"))
            },
            effect = { state("b") == DownloadState.WAIT },
            verify = {
                assertEquals(
                    mapOf("a" to DownloadState.DOWNLOAD, "b" to DownloadState.WAIT, "c" to DownloadState.NONE),
                    states(),
                )
            },
        ),
        ActionCase(
            DownloadService.ACTION_START_ALL,
            arrange = {
                fixture.seedRows(
                    downloadRow("a", time = 3L),
                    downloadRow("b", DownloadState.FAILED, time = 2L),
                    downloadRow("c", DownloadState.FINISH, time = 1L),
                )
            },
            effect = { state("b") == DownloadState.WAIT },
            verify = {
                assertEquals(
                    mapOf("a" to DownloadState.DOWNLOAD, "b" to DownloadState.WAIT, "c" to DownloadState.FINISH),
                    states(),
                )
            },
        ),
        // Brings the service up and changes nothing: with nothing queued it stops again.
        ActionCase(
            DownloadService.ACTION_ATTACH,
            arrange = { fixture.seedRows(downloadRow("a"), downloadRow("b", DownloadState.FINISH)) },
            effect = ::stoppedItself,
            verify = {
                assertEquals(mapOf("a" to DownloadState.NONE, "b" to DownloadState.FINISH), states())
                assertTrue(env.built.isEmpty())
            },
        ),
        ActionCase(
            DownloadService.ACTION_STOP,
            prepare = { fixture.start("a", "b", "c") },
            intent = { intent(DownloadService.ACTION_STOP).putExtra(DownloadService.KEY_ARCID, "b") },
            effect = { state("b") == DownloadState.NONE },
            verify = {
                assertEquals(
                    mapOf("a" to DownloadState.DOWNLOAD, "b" to DownloadState.NONE, "c" to DownloadState.WAIT),
                    states(),
                )
            },
        ),
        ActionCase(
            DownloadService.ACTION_STOP_RANGE,
            prepare = { fixture.start("a", "b", "c") },
            intent = {
                intent(DownloadService.ACTION_STOP_RANGE).putExtra(DownloadService.KEY_ARCID_LIST, arcids("a", "c"))
            },
            effect = { state("a") == DownloadState.NONE },
            verify = {
                // The slot the running one left goes to the next in the queue.
                assertEquals(
                    mapOf("a" to DownloadState.NONE, "b" to DownloadState.DOWNLOAD, "c" to DownloadState.NONE),
                    states(),
                )
            },
        ),
        ActionCase(
            DownloadService.ACTION_STOP_CURRENT,
            prepare = { fixture.start("a", "b") },
            effect = { state("a") == DownloadState.NONE },
            verify = {
                assertEquals(mapOf("a" to DownloadState.NONE, "b" to DownloadState.DOWNLOAD), states())
            },
        ),
        ActionCase(
            DownloadService.ACTION_STOP_ALL,
            prepare = { fixture.start("a", "b") },
            effect = ::stoppedItself,
            verify = {
                assertEquals(mapOf("a" to DownloadState.NONE, "b" to DownloadState.NONE), states())
                assertEquals("nothing was promoted by the stop", listOf("a"), env.built)
            },
        ),
        ActionCase(
            DownloadService.ACTION_DELETE,
            arrange = { fixture.seedRows(downloadRow("a", DownloadState.FINISH), downloadRow("b", DownloadState.FINISH)) },
            intent = { intent(DownloadService.ACTION_DELETE).putExtra(DownloadService.KEY_ARCID, "a") },
            effect = { !manager.containDownloadInfo("a") },
            verify = { assertEquals(mapOf("b" to DownloadState.FINISH), states()) },
        ),
        ActionCase(
            DownloadService.ACTION_DELETE_RANGE,
            arrange = {
                fixture.seedRows(
                    downloadRow("a", DownloadState.FINISH), downloadRow("b"), downloadRow("c", DownloadState.FINISH),
                )
            },
            intent = {
                intent(DownloadService.ACTION_DELETE_RANGE).putExtra(DownloadService.KEY_ARCID_LIST, arcids("a", "b"))
            },
            effect = { !manager.containDownloadInfo("b") },
            verify = { assertEquals(mapOf("c" to DownloadState.FINISH), states()) },
        ),
        // Forgets the finished downloads the done summary has counted so far.
        ActionCase(
            DownloadService.ACTION_CLEAR,
            arrange = {
                fixture.seedRows(
                    downloadRow("a", DownloadState.FINISH, title = "Earlier Book"),
                    downloadRow("b", DownloadState.FINISH, title = "Later Book"),
                )
            },
            prepare = { service ->
                service.onFinish(manager.getDownloadInfo("a")!!)
                settle()
                assertEquals("Succeeded: Earlier Book", text(doneSummary()))
            },
            effect = ::stoppedItself,
            verify = { service ->
                service.onFinish(manager.getDownloadInfo("b")!!)
                settle()
                assertEquals("one download since the clear, not two", "Succeeded: Later Book", text(doneSummary()))
            },
        ),
    )

    /** The "downloads done" notification: the only one that is not ongoing. */
    private fun doneSummary(): Notification {
        val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        return shadowOf(notifications).allNotifications.single { it.flags and Notification.FLAG_ONGOING_EVENT == 0 }
    }

    @Test
    fun everyIntentAction_doesItsJobOnTheDownloads() {
        val declared = DownloadService::class.java.fields
            .filter { it.name.startsWith("ACTION_") }
            .map { it.get(null) as String }
        assertEquals("a case for every action the service declares", declared.sorted(), actionCases.map { it.action }.sorted())

        for (case in actionCases) {
            closeEngine()
            DownloadService.clear()
            newEngine()
            case.arrange()
            val c = createService()
            case.prepare(c.get())

            c.withIntent(case.intent()).startCommand(0, 1)

            awaitUntil(message = "${case.action}: no effect; downloads are ${states()}") { case.effect(c.get()) }
            case.verify(c.get())
        }
    }

    // ── Android 15 foreground-service time limit (audit 2026-12-18 T-10, L-G2) ──

    @Test
    fun systemTimeLimit_pausesEveryDownloadResumably_andStopsTheService() {
        fixture.seedRows(downloadRow("done", DownloadState.FINISH))
        val c = createService()
        val service = c.get()
        fixture.start("running", "queued")
        assertEquals("running", title(foreground(service)))
        val wakeLock = ShadowPowerManager.getLatestWakeLock()
        assertTrue(wakeLock.isHeld)

        service.onTimeout(1, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)

        // Stopped, not failed: both can be started again, and the banner offers them back.
        assertEquals(
            mapOf("queued" to DownloadState.NONE, "running" to DownloadState.NONE, "done" to DownloadState.FINISH),
            states(),
        )
        runBlocking { manager.repo.awaitDbWrites() }
        assertEquals(
            mapOf("queued" to DownloadState.NONE, "running" to DownloadState.NONE, "done" to DownloadState.FINISH),
            runBlocking { fixture.dbRepo.observeDownloadStates().first() },
        )
        val banner = DownloadResumeBanner.consume() as DownloadResumeBanner.Snapshot.TimedOut
        assertEquals(setOf("running", "queued"), banner.arcids.toSet())
        assertEquals(2, banner.count)
        assertEquals("the queued one was not promoted into the freed slot", listOf("running"), env.built)
        // The service leaves the foreground and stops within the system's grace period.
        val shadow = shadowOf(service)
        assertTrue(shadow.isForegroundStopped)
        assertTrue(shadow.notificationShouldRemoved)
        assertTrue(shadow.isStoppedBySelf)

        c.destroy()
        controller = null
        assertFalse("nothing keeps the device awake afterwards", wakeLock.isHeld)
    }

    /** Audit PERF-06 / STAB-06: no wake lock while every running download only waits for the network. */
    @Test
    fun networkWait_releasesTheWakeLockUntilADownloadCanRunAgain() {
        val limitBefore = DownloadSettings.getConcurrentDownloads()
        DownloadSettings.setConcurrentDownloads(2)
        try {
            val service = createService().get()
            fixture.start("wait_a", "wait_b")
            val a = manager.getDownloadInfo("wait_a")!!
            val b = manager.getDownloadInfo("wait_b")!!
            assertEquals(listOf("wait_a", "wait_b"), manager.activeArcids)
            val wakeLock = ShadowPowerManager.getLatestWakeLock()
            assertTrue("held while downloading", wakeLock.isHeld)

            service.onNetworkWait(a, true)
            assertTrue("b still downloads", wakeLock.isHeld)
            service.onNetworkWait(b, true)
            assertFalse("everything waits for the network", wakeLock.isHeld)

            service.onNetworkWait(a, false)
            assertTrue("a resumed", wakeLock.isHeld)
        } finally {
            DownloadSettings.setConcurrentDownloads(limitBefore)
        }
    }

    /** Audit 2026-10-04 C34 / STAB-14: a refused startForeground pauses the queue once, as "system limit". */
    @Test
    fun refusedForeground_pausesActiveDownloadsAsSystemLimited_once() {
        val service = createService().get()
        fixture.start("fgs_refused")
        service.pauseIfForegroundRefused()
        assertEquals(DownloadResumeBanner.Snapshot.None, DownloadResumeBanner.consume())
        assertEquals(DownloadState.DOWNLOAD, state("fgs_refused"))

        service.onForegroundRefused(IllegalStateException("ForegroundServiceStartNotAllowedException"))
        service.pauseIfForegroundRefused()
        assertEquals(
            DownloadResumeBanner.Snapshot.SystemLimited(listOf("fgs_refused"), 1),
            DownloadResumeBanner.consume(),
        )
        assertEquals(DownloadState.NONE, state("fgs_refused"))

        // One pause per refusal.
        fixture.start("fgs_refused")
        service.pauseIfForegroundRefused()
        assertEquals(DownloadResumeBanner.Snapshot.None, DownloadResumeBanner.consume())
        assertEquals(DownloadState.DOWNLOAD, state("fgs_refused"))
    }

    /**
     * Audit 2026-11-15 B2: a refused placeholder followed by a successful
     * promotion to the progress notification leaves the service foreground,
     * so the next command boundary must not pause the queue.
     */
    @Test
    fun successfulPromotion_afterRefusal_doesNotPause() {
        val service = createService().get()
        service.onForegroundRefused(IllegalStateException("ForegroundServiceStartNotAllowedException"))

        // The real path: onStart -> NotificationDelay.startForeground -> promoteToForeground.
        fixture.start("fgs_promoted")
        val progress = foreground(service)
        service.pauseIfForegroundRefused()

        assertEquals(DownloadResumeBanner.Snapshot.None, DownloadResumeBanner.consume())
        assertEquals(DownloadState.DOWNLOAD, state("fgs_promoted"))

        // A later command keeps the progress notification: no placeholder over it.
        service.onStartCommand(null, 0, 2)
        assertSame(progress, shadowOf(service).lastForegroundNotification)
    }

    // ── What the notifications show ──

    /** Everything a notification can show: title, text, expanded lines. */
    private fun shownText(n: Notification): String =
        n.extras.keySet().joinToString("\n") { key ->
            when (val value = n.extras.get(key)) {
                is Array<*> -> value.joinToString("\n")
                else -> value.toString()
            }
        }

    private fun privateRows(endState: DownloadState): List<DownloadInfo> {
        fixture.seedRows(
            downloadRow("Private_Book", endState, title = "Private Book"),
            downloadRow("Private_Sequel", endState, title = "Private Sequel"),
        )
        return listOf("Private_Book", "Private_Sequel").map { manager.getDownloadInfo(it)!! }
    }

    /**
     * Ends "Private Book" and "Private Sequel" in [endState] after the
     * service showed the first as started; returns the progress notification
     * and the done summary after one and after both.
     */
    private fun progressAndDoneNotifications(endState: DownloadState): List<Notification> {
        closeEngine()
        DownloadService.clear()
        newEngine()
        val stored = privateRows(endState)
        val service = createService().get()

        service.onStart(stored[0])
        val progress = foreground(service)
        val summaries = stored.map { info ->
            service.onFinish(info)
            settle()
            doneSummary()
        }
        return listOf(progress) + summaries
    }

    private fun withAppLock(block: () -> Unit) {
        SecureCredentialStore.initializeForTesting(
            context.getSharedPreferences("download_service_redact_test", Context.MODE_PRIVATE)
        )
        try {
            AppLockCredentials.setPattern("0123")
            block()
        } finally {
            SecureCredentialStore.clear()
        }
    }

    @Test
    fun notifications_nameTheDownload() {
        assertFalse(SecuritySettings.isLockEnabled())

        val (progress, oneDone, bothDone) = progressAndDoneNotifications(DownloadState.FINISH)

        assertTrue(shownText(progress), "Private Book" in shownText(progress))
        assertTrue(shownText(oneDone), "Private Book" in shownText(oneDone))
        assertTrue(shownText(bothDone), "Private Sequel" in shownText(bothDone))
    }

    @Test
    fun notifications_withAnAppLock_neverNameTheDownload() = withAppLock {
        for (endState in listOf(DownloadState.FINISH, DownloadState.FAILED)) {
            val shown = progressAndDoneNotifications(endState)

            assertTrue(context.getString(R.string.download_service) in shownText(shown[0]))
            for (notification in shown) {
                assertFalse(shownText(notification), "Private" in shownText(notification))
            }
        }
    }

    /**
     * The progress notification of a running download, redrawn for a page
     * that landed ([DownloadService.onGetPage] / onDownload) and then for a
     * network wait.
     */
    private fun progressThenWaitingNotifications(tank: String? = null): List<Notification> {
        val c = createService()
        val service = c.get()
        fixture.start("Private_Book")
        val info = manager.getDownloadInfo("Private_Book")!!.apply { title = "Private Book" }
        if (tank != null) {
            runBlocking { fixture.dbRepo.putTankGroup("TANK_1", info.serverProfileId, tank, listOf("Private_Book")) }
            awaitUntil(message = "the tank group never reached the manager") {
                manager.tankGroupFor("Private_Book") != null
            }
        }
        foreground(service)

        service.onGetPage(info)
        val progress = foreground(service)
        assertEquals("a progress line, not the placeholder", "0 B/S", text(progress)?.substringBefore(","))

        service.onNetworkWait(info, true)
        val waiting = foreground(service)
        assertEquals(context.getString(R.string.download_waiting_for_network), text(waiting))
        return listOf(progress, waiting)
    }

    @Test
    fun progressAndNetworkWait_nameTheDownload() {
        val (progress, waiting) = progressThenWaitingNotifications()

        assertEquals("Private Book", title(progress))
        assertEquals("Private Book", title(waiting))
    }

    @Test
    fun progressAndNetworkWait_withAnAppLock_neverNameTheDownload() = withAppLock {
        for (notification in progressThenWaitingNotifications()) {
            assertEquals(context.getString(R.string.download_service), title(notification))
            assertFalse(shownText(notification), "Private" in shownText(notification))
        }
    }

    /** A tankoubon is one download: its member's notifications carry the tank's name. */
    @Test
    fun aTankMember_showsTheTanksName_whileDownloadingAndWhileWaitingForTheNetwork() {
        val (progress, waiting) = progressThenWaitingNotifications(tank = "Secret Series")

        assertEquals("Secret Series", title(progress))
        assertEquals("Secret Series", title(waiting))
    }

    @Test
    fun aTankMember_withAnAppLock_showsNeitherItsTitleNorTheTanksName() = withAppLock {
        for (notification in progressThenWaitingNotifications(tank = "Secret Series")) {
            assertEquals(context.getString(R.string.download_service), title(notification))
            val shown = shownText(notification)
            assertFalse(shown, "Private" in shown || "Secret" in shown)
        }
    }

    @Test
    fun resumingFromANetworkWait_redrawsTheProgress() {
        val service = createService().get()
        fixture.start("resumed")
        val info = manager.getDownloadInfo("resumed")!!
        service.onGetPage(info)
        service.onNetworkWait(info, true)
        assertEquals(context.getString(R.string.download_waiting_for_network), text(foreground(service)))

        service.onNetworkWait(info, false)
        service.onGetPage(info)
        val resumed = foreground(service)
        assertFalse("the indeterminate waiting bar is gone", resumed.extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE))
        assertEquals("a progress line again", "0 B/S", text(resumed)?.substringBefore(","))
    }
}
