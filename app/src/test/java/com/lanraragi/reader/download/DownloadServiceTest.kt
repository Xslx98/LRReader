package com.lanraragi.reader.download

import com.lanraragi.reader.stubNetworkModule
import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.containedTestScope
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.DownloadDbRepository
import com.lanraragi.reader.dao.HistoryRepository
import com.lanraragi.reader.dao.toArchive
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.module.IDataModule
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import com.lanraragi.reader.dao.DownloadState

/**
 * Service-level tests of [DownloadService]'s command handling (audit
 * 2026-10-04 C08/C09): a command that throws does not stall the queue, and
 * the service stops itself only with the startId of the last handled
 * command, so Android keeps it alive while a newer start is pending.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class DownloadServiceTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var scope: CoroutineScope
    private lateinit var manager: DownloadManager
    private var controller: ServiceController<DownloadService>? = null

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Settings.initialize(context)
        // Own the network module too: with a usable client the manager's
        // background rating sync would run into this test's data module.
        ServiceRegistry.initializeForTest(CoroutineModule(), network = stubNetworkModule())
        scope = containedTestScope()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        val repo = DownloadDbRepository(db.archiveLocalStateDao(), db.downloadDao(), db, Dispatchers.Unconfined)
        ServiceRegistry.overrideForTest(
            data = object : IDataModule {
                override val searchHistoryRepository get() = unset()
                override val downloadDbRepository get() = repo
                override val downloadManager get() = manager
                override val favouriteStatusRouter get() = unset()
                override val historyRepository get() = HistoryRepository(db.archiveLocalStateDao(), db)
                override val profileRepository get() = unset()
                override val profileLookupCache get() = unset()
                override val quickSearchRepository get() = unset()
                override val favoritesRepository get() = unset()
                override val archiveDetailCache get() = unset()
                override fun clearArchiveDetailCache() {}
            }
        )
        ShadowLooper.idleMainLooper()
        manager = DownloadManager(context, scope)
        runBlocking { manager.awaitInitAsync() }
        ShadowLooper.idleMainLooper()
    }

    @After
    fun tearDown() {
        controller?.destroy()
        scope.cancel()
        ShadowLooper.idleMainLooper()
        db.close()
        // Leave the registry as an uninitialized one behaves: every member
        // throws an Exception (not an Error), which later tests in this
        // Robolectric sandbox rely on when they do not install their own.
        ServiceRegistry.initializeForTest(data = UnsetDataModule)
    }

    private object UnsetDataModule : IDataModule {
        override val searchHistoryRepository get() = unset()
        override val downloadDbRepository get() = unset()
        override val downloadManager get() = unset()
        override val favouriteStatusRouter get() = unset()
        override val historyRepository get() = unset()
        override val profileRepository get() = unset()
        override val profileLookupCache get() = unset()
        override val quickSearchRepository get() = unset()
        override val favoritesRepository get() = unset()
        override val archiveDetailCache get() = unset()
        override fun clearArchiveDetailCache() {}
    }

    private fun intent(action: String) = Intent(context, DownloadService::class.java).setAction(action)

    @Test
    fun throwingCommand_doesNotStallLaterCommands() {
        val c = Robolectric.buildService(DownloadService::class.java).create().also { controller = it }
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
        val c = Robolectric.buildService(DownloadService::class.java).create().also { controller = it }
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
        val busy = com.lanraragi.reader.dao.DownloadInfo().apply { arcid = "attach_busy"; title = "A" }
        manager.scheduler.activeTasks.add(busy)
        try {
            val c = Robolectric.buildService(DownloadService::class.java).create().also { controller = it }
            c.withIntent(intent(DownloadService.ACTION_ATTACH)).startCommand(0, 1)
            val handled = DownloadService::class.java.getDeclaredField("lastHandledStartId")
                .apply { isAccessible = true }
            awaitUntil(message = "attach never handled") { handled.getInt(c.get()) == 1 }
            assertFalse("busy manager: no self-stop", shadowOf(c.get()).isStoppedBySelf)
        } finally {
            manager.scheduler.activeTasks.remove(busy)
        }
    }

    @Test
    fun attach_withNothingQueued_stopsTheService() {
        val c = Robolectric.buildService(DownloadService::class.java).create().also { controller = it }
        c.withIntent(intent(DownloadService.ACTION_ATTACH)).startCommand(0, 1)
        awaitUntil(message = "idle attach never stopped the service") {
            shadowOf(c.get()).stopSelfResultId == 1
        }
    }

    /** Audit PERF-06 / STAB-06: no wake lock while every running download only waits for the network. */
    @Test
    fun networkWait_releasesTheWakeLockUntilADownloadCanRunAgain() {
        val a = com.lanraragi.reader.dao.DownloadInfo().apply { arcid = "wait_a"; title = "A" }
        val b = com.lanraragi.reader.dao.DownloadInfo().apply { arcid = "wait_b"; title = "B" }
        manager.scheduler.activeTasks.addAll(listOf(a, b))
        try {
            val service = Robolectric.buildService(DownloadService::class.java).create()
                .also { controller = it }.get()
            val wakeLock = org.robolectric.shadows.ShadowPowerManager.getLatestWakeLock()
            assertTrue("held while downloading", wakeLock.isHeld)

            service.onNetworkWait(a, true)
            assertTrue("b still downloads", wakeLock.isHeld)
            service.onNetworkWait(b, true)
            assertFalse("everything waits for the network", wakeLock.isHeld)

            service.onNetworkWait(a, false)
            assertTrue("a resumed", wakeLock.isHeld)
        } finally {
            manager.scheduler.activeTasks.removeAll(listOf(a, b))
        }
    }

    /** Audit 2026-10-04 C34 / STAB-14: a refused startForeground pauses the queue once, as "system limit". */
    @Test
    fun refusedForeground_pausesActiveDownloadsAsSystemLimited_once() {
        DownloadResumeBanner.clear()
        val info = com.lanraragi.reader.dao.DownloadInfo().apply { arcid = "fgs_refused"; title = "T" }
        manager.addDownload(info.toArchive(), null, DownloadState.NONE)
        manager.allDownloadInfoList.first { it.arcid == "fgs_refused" }.state = DownloadState.WAIT

        val c = Robolectric.buildService(DownloadService::class.java).create().also { controller = it }
        val service = c.get()
        service.pauseIfForegroundRefused()
        assertEquals(DownloadResumeBanner.Snapshot.None, DownloadResumeBanner.consume())

        service.onForegroundRefused(IllegalStateException("ForegroundServiceStartNotAllowedException"))
        service.pauseIfForegroundRefused()
        assertEquals(
            DownloadResumeBanner.Snapshot.SystemLimited(listOf("fgs_refused"), 1),
            DownloadResumeBanner.consume(),
        )

        // One pause per refusal.
        manager.allDownloadInfoList.first { it.arcid == "fgs_refused" }.state = DownloadState.WAIT
        service.pauseIfForegroundRefused()
        assertEquals(DownloadResumeBanner.Snapshot.None, DownloadResumeBanner.consume())
    }

    /**
     * Audit 2026-11-15 B2: a refused placeholder followed by a successful
     * promotion to the progress notification leaves the service foreground,
     * so the next command boundary must not pause the queue.
     */
    @Test
    fun successfulPromotion_afterRefusal_doesNotPause() {
        DownloadResumeBanner.clear()
        val info = com.lanraragi.reader.dao.DownloadInfo().apply { arcid = "fgs_promoted"; title = "T" }
        manager.addDownload(info.toArchive(), null, DownloadState.NONE)
        val stored = manager.allDownloadInfoList.first { it.arcid == "fgs_promoted" }
        stored.state = DownloadState.WAIT

        val c = Robolectric.buildService(DownloadService::class.java).create().also { controller = it }
        val service = c.get()
        service.onForegroundRefused(IllegalStateException("ForegroundServiceStartNotAllowedException"))

        // The real path: onStart -> NotificationDelay.startForeground -> promoteToForeground.
        service.onStart(stored)
        shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))
        val progress = shadowOf(service).lastForegroundNotification
        service.pauseIfForegroundRefused()

        assertEquals(DownloadResumeBanner.Snapshot.None, DownloadResumeBanner.consume())
        assertEquals(DownloadState.WAIT, stored.state)

        // A later command keeps the progress notification: no placeholder over it.
        service.onStartCommand(null, 0, 2)
        assertSame(progress, shadowOf(service).lastForegroundNotification)
    }

    // ── With an app lock, notifications never name what is downloaded ──

    /** Everything a notification can show: title, text, expanded lines. */
    private fun shownText(n: android.app.Notification): String =
        n.extras.keySet().joinToString("\n") { key ->
            when (val value = n.extras.get(key)) {
                is Array<*> -> value.joinToString("\n")
                else -> value.toString()
            }
        }

    /**
     * Starts a download of "Private Book" and ends it and "Private Sequel"
     * in [endState]; returns the progress notification and the done summary
     * after one and after both.
     */
    private fun progressAndDoneNotifications(endState: DownloadState): List<android.app.Notification> {
        DownloadService.clear()
        try {
            val stored = listOf("Private Book", "Private Sequel").map { title ->
                val info = com.lanraragi.reader.dao.DownloadInfo().apply { arcid = title.replace(' ', '_'); this.title = title }
                manager.addDownload(info.toArchive(), null, DownloadState.NONE)
                manager.allDownloadInfoList.first { it.arcid == info.arcid }.also { it.state = DownloadState.WAIT }
            }
            val service = Robolectric.buildService(DownloadService::class.java).create().also { controller = it }.get()
            val notifications = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            fun settle() = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(3))

            service.onStart(stored[0])
            settle()
            val progress = shadowOf(service).lastForegroundNotification
            val summaries = stored.map { info ->
                info.state = endState
                service.onFinish(info)
                settle()
                shadowOf(notifications).allNotifications.single { it !== progress }
            }
            return listOf(progress) + summaries
        } finally {
            DownloadService.clear()
        }
    }

    private fun withAppLock(block: () -> Unit) {
        com.lanraragi.reader.server.SecureCredentialStore.initializeForTesting(
            context.getSharedPreferences("download_service_redact_test", Context.MODE_PRIVATE)
        )
        try {
            com.lanraragi.reader.security.AppLockCredentials.setPattern("0123")
            block()
        } finally {
            com.lanraragi.reader.server.SecureCredentialStore.clear()
        }
    }

    @Test
    fun notifications_nameTheDownload() {
        assertFalse(com.lanraragi.reader.settings.SecuritySettings.isLockEnabled())

        val (progress, oneDone, bothDone) = progressAndDoneNotifications(DownloadState.FINISH)

        assertTrue(shownText(progress), "Private Book" in shownText(progress))
        assertTrue(shownText(oneDone), "Private Book" in shownText(oneDone))
        assertTrue(shownText(bothDone), "Private Sequel" in shownText(bothDone))
    }

    @Test
    fun notifications_withAnAppLock_neverNameTheDownload() = withAppLock {
        for (endState in listOf(DownloadState.FINISH, DownloadState.FAILED)) {
            val shown = progressAndDoneNotifications(endState)

            assertTrue(context.getString(com.lanraragi.reader.R.string.download_service) in shownText(shown[0]))
            for (notification in shown) {
                assertFalse(shownText(notification), "Private" in shownText(notification))
            }
        }
    }
}

/** Same failure an uninitialized [ServiceRegistry] gives: an Exception, which callers' catch blocks handle. */
private fun unset(): Nothing = throw IllegalStateException("ServiceRegistry.dataModule not set up in this test")
