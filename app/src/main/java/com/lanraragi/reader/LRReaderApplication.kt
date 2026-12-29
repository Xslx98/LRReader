/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.lanraragi.reader

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.ComponentName
import android.content.Context
import androidx.core.content.edit
import android.content.Intent
import android.content.ServiceConnection
import android.content.res.Resources
import android.os.Bundle
import android.os.Debug
import android.os.StrictMode
import android.os.Trace
import android.util.Log
import com.lanraragi.reader.util.LocaleContext
import com.lanraragi.framework.scene.SceneApplication
import com.lanraragi.reader.reading.ReaderPageCache
import com.lanraragi.reader.reading.PageOrientationStore
import com.lanraragi.reader.reading.SpreadPairingStore
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.module.AppModule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.lanraragi.reader.settings.AppLockGate
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.download.DownloadDirMarkerBackfill
import com.lanraragi.reader.download.DownloadDirMigration
import com.lanraragi.reader.download.DuplicateDirPointerRepair
import com.lanraragi.reader.download.DownloadDirs
import com.lanraragi.reader.settings.DownloadSettings
import com.lanraragi.reader.settings.PrivacySettings
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.framework.lib.image.ImageTelemetry
import android.os.Handler
import android.os.Looper
import com.lanraragi.reader.util.FileUtils
import com.lanraragi.reader.storage.StorageFile
import com.lanraragi.framework.util.ExceptionUtils
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale
import com.lanraragi.reader.diagnostics.Crash
import com.lanraragi.reader.diagnostics.Analytics
import com.lanraragi.reader.diagnostics.DiagLog
import com.lanraragi.reader.dao.legacy.LegacyDb
import com.lanraragi.reader.storage.NoMediaFiles

class LRReaderApplication : SceneApplication() {

    private val mainHandler = Handler(Looper.getMainLooper())

    /** True once [onCreate] has booted the app; never in the :phoenix process. */
    private var initialized = false

    override fun attachBaseContext(base: Context) {
        // Apply locale before super.attachBaseContext() so the Application context
        // uses the correct language. Settings is not yet initialized here, so read
        // the preference directly from SharedPreferences and resolve it via the
        // shared AppearanceSettings.resolveAppLocale (same logic BaseActivity uses).
        // The :phoenix process only relaunches the app: it reads the preference
        // but leaves syncing it with the system's per-app language to the app.
        var locale: Locale? = null
        try {
            val prefs = androidx.preference.PreferenceManager.getDefaultSharedPreferences(base)
            val language = if (ProcessRebirth.isPhoenixProcess(Application.getProcessName())) {
                prefs.getString(AppearanceSettings.KEY_APP_LANGUAGE, "system")
            } else {
                AppearanceSettings.syncAppLanguage(base, prefs)
            }
            locale = AppearanceSettings.resolveAppLocale(language)
        } catch (e: Exception) {
            Log.w(TAG, "Failed to read language preference, using system locale", e)
        }

        if (locale == null) {
            locale = Resources.getSystem().configuration.locale
        }
        // MUST stay a raw ContextImpl (no ContextWrapper shell):
        // ActivityThread.handleReceiver casts getBaseContext() to ContextImpl,
        // so a wrapped Application base crashes every manifest receiver —
        // caught live by the continue-reading AppWidgetProvider smoke test.
        super.attachBaseContext(LocaleContext.applicationBase(base, locale))
    }

    @SuppressLint("StaticFieldLeak") // Safe: Application instance is process-scoped
    override fun onCreate() {
        registerActivityLifecycleCallbacks(activityRecorder)
        // The :phoenix process only hosts PhoenixActivity for a restart; none of
        // the boot work below belongs there (STAB-10).
        if (ProcessRebirth.isPhoenixProcess(Application.getProcessName())) {
            super.onCreate()
            return
        }
        instance = this
        // First: the crash handler below writes into AppConfig.getCrashDir(), and a
        // crash in any later initialiser must still leave a report (audit C06).
        AppConfig.initialize(this)

        // Touch AppModule.bootScope so that bootCEH/bootScope/activeProfileIdDeferred
        // are constructed before any other initialization that might want to launch
        // boot-time work. ServiceRegistry is not yet initialized at this point — any
        // coroutines launched from onCreate() before that point must use bootScope.
        AppModule.bootScope

        installCrashHandling()

        super.onCreate()

        installDebugStrictMode()

        // INF-9: SecureCredentialStore.initialize() spends 50-200ms on KeyStore binder
        // calls + encrypted-pref decryption. Run it on bootScope so it overlaps
        // the remaining main-thread initializers and the Activity launch window;
        // the store's readiness gate holds any reader that arrives early.
        val authInitJob = SecureCredentialStore.scheduleInitialize(this, AppModule.bootScope)

        initMainThreadSingletons()
        launchActiveProfileLoad(authInitJob)
        launchLegacyMigrations()
        installSessionEndListeners()
        registerBaselineShortcuts()
        initServiceRegistry()
        launchExitInfoRecording()
        launchProgressOutboxFlush()
        // Eagerly start the profile snapshot collector. Interceptors and the
        // download worker need a populated snapshot before their first read;
        // touching the lazy here kicks off the Room flow on app scope.
        ServiceRegistry.dataModule.profileLookupCache

        launchDownloadRootUriBackfill()

        // Image.initialize is cheap and must run before any decode (audit C11).
        Image.initialize(this)

        purgeHttpCacheOnce()
        purgeLegacyCoverCacheOnce()
        purgeImportedArchiveRowsOnce()
        launchDownloadDirMigrations()
        installAppLockRelock()
        launchBootHousekeeping()

        if (DEBUG_PRINT_NATIVE_MEMORY || DEBUG_PRINT_IMAGE_COUNT) {
            debugPrint()
        }

        initialized = true
    }

    /**
     * Saves a crash log for an uncaught exception (always before onCreate
     * finishes, afterwards only with the crash-log setting on), then hands
     * the exception to the previous handler.
     */
    private fun installCrashHandling() {
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                // Always save crash file if onCreate() is not done
                if (!initialized || PrivacySettings.getSaveCrashLog()) {
                    Crash.saveCrashLog(instance, e)
                }
            } catch (e: Throwable) {
                Log.e(TAG, "Failed to save crash log", e)
            }

            handler?.uncaughtException(t, e)
        }
    }

    private fun installDebugStrictMode() {
        // Debug-only StrictMode: penaltyLog surfaces main-thread disk/network
        // work and leaked closables during development (this class of bug —
        // e.g. a Room-flow JSON decode landing on main — is otherwise
        // invisible until it janks). Never enabled in release; log-only so
        // the known deliberate boot reads (locale prefs in attachBaseContext,
        // Settings warm-up below) show up without killing anything.
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(
                StrictMode.ThreadPolicy.Builder()
                    .detectDiskReads()
                    .detectDiskWrites()
                    .detectNetwork()
                    .penaltyLog()
                    .build()
            )
            StrictMode.setVmPolicy(
                StrictMode.VmPolicy.Builder()
                    .detectLeakedClosableObjects()
                    // The detector GalleryActivity's dead block always meant
                    // to install (it called this after build()).
                    .detectFileUriExposure()
                    .penaltyLog()
                    .build()
            )
        }
    }

    private fun initMainThreadSingletons() {
        // Wrap each main-thread initialiser in a Trace section so cold-start
        // profiles in Android Studio Profiler / perfetto show exactly which
        // step dominates LRReaderApplication.onCreate. Tracing is built into the OS
        // and is essentially free at runtime — kept enabled for release too
        // so production cold-start traces are not a black box.
        trace("LRRApp.GetText.init") { GetText.initialize(this) }
        // The framework image decoder reports failures through this sink; it does
        // not import the app's diagnostics itself.
        ImageTelemetry.sink = object : ImageTelemetry.Sink {
            override fun recordException(e: Throwable) = Analytics.recordException(e)
            override fun logError(tag: String, message: String, e: Throwable) {
                DiagLog.e(tag, message, e)
            }
        }
        trace("LRRApp.Settings.init") { Settings.initialize(this) }
        // Single-archive progress PUTs that failed are kept here until the
        // network returns (audit 2026-10-04 C20); see launchProgressOutboxFlush.
        com.lanraragi.reader.reading.ArchiveProgressOutbox.install(this)
        // The retired tank-tag outbox's queue: member tags are no longer
        // copied into tanks (the server shows them there itself).
        deleteSharedPreferences(RETIRED_TANK_TAG_OUTBOX_PREFS)
        // Before any DownloadManager exists: its first load records the queue a
        // killed process left behind, which must reach disk (A47).
        com.lanraragi.reader.download.DownloadResumeBanner.interruptedStore =
            com.lanraragi.reader.download.PrefsInterruptedStore(Settings.getPreferences())
        // /api/info facts worth keeping across launches (excluded_namespaces feeds
        // the offline reading-stats page; the round-trip only happens on connect).
        com.lanraragi.reader.server.ServerCapabilityCache.attachStore(
            com.lanraragi.reader.server.PrefsServerCapabilityStore(Settings.getPreferences())
        )
        trace("LRRApp.LegacyDb.init") { LegacyDb.initialize(this) }
    }

    private fun launchActiveProfileLoad(authInitJob: Job) {
        // Load active server profile into ServerSession asynchronously, and verify
        // every profile has its API key still encrypted in storage. If any profile
        // lost its key (KeyStore down or partial corruption) we flag reauth so the
        // MainActivity dialog directs the user to re-enter credentials.
        // ServiceRegistry is not yet initialized, so use AppModule.bootScope which
        // is supervised and routes uncaught exceptions through bootCEH.
        AppModule.bootScope.launch {
            var resolvedId: Long? = null
            try {
                // INF-9: the calls below read+write encrypted prefs - wait for the
                // async initialize. Inside the try so the finally still completes
                // activeProfileIdDeferred if join() ever throws.
                authInitJob.join()
                // A plaintext app-lock pattern from the oldest versions is hashed now, not inside a getter.
                com.lanraragi.reader.settings.SecuritySettings.migrateLegacyPattern()
                val dao = com.lanraragi.reader.dao.AppDatabase.getInstance(this@LRReaderApplication).miscDao()
                // Pre-v2.5 installs kept the active server in the secure store too.
                com.lanraragi.reader.server.LegacyActiveSessionMigration.run(dao)
                val allProfiles = dao.getAllServerProfiles()
                ServerSession.markReauthIfProfilesUnprotected(allProfiles.map { it.id })
                val activeProfile = allProfiles.firstOrNull { it.isActive }
                if (activeProfile != null) {
                    resolvedId = activeProfile.id
                    // Pre-C37 progress was keyed by arcid alone: it belongs to this profile.
                    com.lanraragi.reader.reading.LocalReadingProgress.migrateLegacy(
                        com.lanraragi.reader.reading.LocalReadingProgress.prefs(this@LRReaderApplication),
                        activeProfile.id,
                    )
                }
            } catch (e: com.lanraragi.reader.server.LRRSecureStorageUnavailableException) {
                // Log.e, not Log.w: R8 cannot strip a Throwable-carrying Log.w
                // from this coroutine body, and the CI DEX check forbids it.
                Log.e(TAG, "KeyStore unavailable during profile load", e)
                // KeyStore unavailable — markReauthIfProfilesUnprotected already flagged
                // it (or initialize() did), and MainActivity will surface the dialog.
            } catch (e: Exception) {
                Log.e(TAG, "Failed to load server profiles during init", e)
                // Surface non-KeyStore failures (DB corruption, migration error,
                // generic loader exception) to the first UI that can show a
                // dialog. Without this the failure was completely silent — user
                // saw the app come up as if no profiles existed, with no way
                // to distinguish "fresh install" from "DB blew up".
                AppModule.bootProfileLoadError.value = e
                Analytics.recordException(e)
            } finally {
                // Always complete the deferred so awaiters never hang, even on the
                // failure path. complete() is a no-op if already completed.
                AppModule.activeProfileIdDeferred.complete(resolvedId)
            }
            // The query above opened the database; a corrupt file was moved
            // aside silently on the way. Tell the user once (REL-02).
            publishDatabaseResetNotice()
            com.lanraragi.reader.util.suspendRunCatching {
                val db = com.lanraragi.reader.dao.AppDatabase.getInstance(this@LRReaderApplication)
                val state = db.miscDao().directionState()
                if (state.pending != null) {
                    com.lanraragi.reader.backup.DirectionBackup.finish(db, Settings.getPreferences())
                }
                if (com.lanraragi.reader.reading.ReadingDirections.AVAILABLE) {
                    com.lanraragi.reader.settings.DirectionDefaults.boot(this@LRReaderApplication, state.fresh, Settings.getPreferences())
                }
            }.onFailure { Log.e(TAG, "Could not resume direction restore", it) }
        }
    }

    private fun launchLegacyMigrations() {
        // Legacy migration — runs once on first launch after upgrading from old DB format.
        // ServiceRegistry is not yet initialized, so use AppModule.bootScope.
        AppModule.bootScope.launch {
            if (LegacyDb.needMerge()) {
                LegacyDb.mergeOldDB(this@LRReaderApplication)
            }
        }

        // Legacy search-history import — one-time lift of the retired
        // SearchDatabase file into the per-profile Room store (issue #12).
        // Waits for the resolved active profile; without one (fresh install
        // mid-onboarding) the file stays put and the import retries next boot.
        AppModule.bootScope.launch {
            try {
                val profileId = AppModule.activeProfileIdDeferred.await()
                if (profileId != null) {
                    com.lanraragi.reader.dao.LegacySearchHistoryImporter.importIfPresent(
                        this@LRReaderApplication,
                        com.lanraragi.reader.dao.AppDatabase.getInstance(this@LRReaderApplication),
                        profileId,
                    )
                }
            } catch (e: Exception) {
                Log.w(TAG, "legacy search-history import launch failed")
            }
        }
    }

    private fun installSessionEndListeners() {
        // Continue-reading shortcut publisher rides the reading-session-end
        // seam (issue #15). Registration is cheap; work happens per session end.
        com.lanraragi.reader.shortcuts.ContinueReadingShortcut.install()

        // Continue-reading home-screen widget rides the same seam (issue #9);
        // per-event work no-ops unless a widget instance is actually placed.
        com.lanraragi.reader.appwidget.ContinueReadingWidget.install()
        // Keeps the history snapshot's progress at where sessions end (A20).
        com.lanraragi.reader.reading.ReadingSnapshotRecorder.install()

        // Daily reading aggregate rides the same seam (issue #20): one row per
        // (day x profile), accumulating history for future trend features.
        com.lanraragi.reader.stats.DailyReadingAggregateRecorder.install()
    }

    private fun registerBaselineShortcuts() {
        // Baseline launcher shortcuts, dynamically registered so they exist on
        // the .debug application id too (INF-10, issue #17). Binder calls —
        // keep off the cold-start main thread.
        AppModule.bootScope.launch {
            try {
                com.lanraragi.reader.shortcuts.AppShortcuts.registerBaseline(this@LRReaderApplication)
            } catch (e: Exception) {
                Log.w(TAG, "baseline shortcut registration failed")
            }
        }
    }

    private fun initServiceRegistry() {
        // Initialize ServiceRegistry (must be after Settings/LegacyDb)
        trace("LRRApp.ServiceRegistry.init") { ServiceRegistry.initialize(this) }
        // Start loading the server profiles now: the launch decision and the
        // first requests read the active server from them.
        ServiceRegistry.dataModule.profileLookupCache
        // Eagerly start network monitoring so isAvailable() is ready before first API call
        ServiceRegistry.networkModule.networkMonitor
        // Build the cover image loader (OkHttp client, caches) off the main
        // thread so the first list bind does not pay for it (2.4 P1: the
        // lazy build on first bind fattened the cold-start TTFD tail).
        ServiceRegistry.coroutineModule.ioScope.launch {
            ServiceRegistry.clientModule.coverImageLoader
        }
    }

    private fun launchExitInfoRecording() {
        // ANRs and native crashes of earlier processes never reach the JVM handler;
        // the system keeps their exit reasons (API 30+). Audit 2026-10-04 C06 / R5.
        ServiceRegistry.coroutineModule.ioScope.launch {
            val store = Crash.store()
            if (store != null && PrivacySettings.getSaveCrashLog()) {
                com.lanraragi.reader.diagnostics.ExitInfoRecorder.recordAtBoot(
                    this@LRReaderApplication, store, Settings.getPreferences()
                )
            }
        }
    }

    private fun launchProgressOutboxFlush() {
        // Push reading progress that failed offline, at start and on every
        // return of connectivity (audit 2026-10-04 C20).
        ServiceRegistry.coroutineModule.ioScope.launch {
            ServiceRegistry.networkModule.networkMonitor.isAvailableFlow
                .filter { it }
                .collect {
                    com.lanraragi.reader.reading.ArchiveProgressOutbox.flushToServers()
                    com.lanraragi.reader.reading.TankProgressOutbox.flushToServers(this@LRReaderApplication)
                }
        }
    }

    private fun launchDownloadRootUriBackfill() {
        // One-shot v25→v26 backfill: any download row whose
        // DOWNLOAD_ROOT_URI is still NULL pre-dates the schema bump,
        // so adopt the user's current download-location URI as its
        // persistent root. The DAO UPDATE is gated on the column being
        // NULL — subsequent boots are no-ops, even after the user
        // changes the location again.
        ServiceRegistry.coroutineModule.ioScope.launch {
            try {
                val rootUri = DownloadSettings.getCurrentDownloadRootUri()
                if (!rootUri.isNullOrEmpty()) {
                    ServiceRegistry.dataModule.downloadDbRepository
                        .backfillDownloadRootUri(rootUri)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Download root URI backfill failed; will retry next boot", t)
            }
        }
    }

    private fun purgeHttpCacheOnce() {
        // One-time http_cache purge (audit #29): thumbnails used to be
        // disk-cached twice — Conaco's BeerBelly cache AND the shared OkHttp
        // http_cache. Conaco now fetches through a cache-less client, but
        // installs upgraded from older versions still carry up to 200 MB of
        // duplicate thumbnail bodies that nothing would ever evict (the cache
        // only trims on writes, and thumbnails were its only writer). A pref
        // guard makes later boots zero-cost. Runs after ServiceRegistry init
        // so the module's own Cache instance does the eviction (never open a
        // second Cache over the same directory).
        ServiceRegistry.coroutineModule.ioScope.launch {
            try {
                val prefs = getSharedPreferences("boot_cleanup", MODE_PRIVATE)
                if (!prefs.getBoolean("http_cache_thumb_purge_done", false)) {
                    ServiceRegistry.networkModule.cache.evictAll()
                    prefs.edit { putBoolean("http_cache_thumb_purge_done", true) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "http_cache one-time purge failed")
            }
        }
    }

    private fun purgeLegacyCoverCacheOnce() {
        // One-time purge of the removed Conaco loader's cache directories
        // (2.4 P1: covers moved to Coil's own cache dir); nothing trims them
        // any more. Retried on the next boot when a delete fails.
        ServiceRegistry.coroutineModule.ioScope.launch {
            val prefs = getSharedPreferences("boot_cleanup", MODE_PRIVATE)
            if (!prefs.getBoolean("legacy_cover_cache_purged", false) &&
                com.lanraragi.reader.cover.LegacyCoverCache.purge(cacheDir)
            ) {
                prefs.edit { putBoolean("legacy_cover_cache_purged", true) }
            }
        }
    }

    private fun purgeImportedArchiveRowsOnce() {
        // One-time purge of legacy imported-archive rows (audit #69): the
        // import-local-archive feature was removed 2026-08-05; its rows
        // (content:// archiveUri) can neither be opened nor re-downloaded.
        // Pref guard makes later boots zero-cost. Runs off-main until the
        // manager is initialized, then purges on the main thread (the
        // manager's collections are main-thread-only).
        ServiceRegistry.coroutineModule.ioScope.launch {
            try {
                val prefs = getSharedPreferences("boot_cleanup", MODE_PRIVATE)
                if (!prefs.getBoolean("imported_archive_rows_purged", false)) {
                    val manager = ServiceRegistry.dataModule.downloadManager
                    manager.awaitInitAsync()
                    withContext(Dispatchers.Main) { manager.purgeImportedArchiveRows() }
                    prefs.edit { putBoolean("imported_archive_rows_purged", true) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "imported-archive row purge failed")
            }
        }
    }

    private fun launchDownloadDirMigrations() {
        // One-time rename of `<arcid>-<title>` download directories to the
        // title-only rule (DownloadDirNaming). Downloads never auto-resume
        // at boot (WAIT/DOWNLOAD rows are reset to NONE on load), so the
        // directories are quiescent here; the migration still re-checks
        // each row's state and leaves anything active or failing for the
        // next boot, setting the pref guard only once every row is done.
        ServiceRegistry.coroutineModule.ioScope.launch {
            try {
                val prefs = getSharedPreferences("boot_cleanup", MODE_PRIVATE)
                if (!prefs.getBoolean(DownloadDirMigration.PREF_DONE, false)) {
                    val outcome = DownloadDirMigration(
                        ServiceRegistry.dataModule.downloadDbRepository,
                        DownloadDirs::resolveRootDir,
                    ).run()
                    if (BuildConfig.DEBUG) Log.i(TAG, "Download dir migration: ${outcome.results}")
                    if (outcome.complete) prefs.edit { putBoolean(DownloadDirMigration.PREF_DONE, true) }
                }
                if (!prefs.getBoolean(DuplicateDirPointerRepair.PREF_DONE, false)) {
                    DuplicateDirPointerRepair(ServiceRegistry.dataModule.downloadDbRepository).run()
                    prefs.edit { putBoolean(DuplicateDirPointerRepair.PREF_DONE, true) }
                }
                // After the rename pass, so markers land in the final directories.
                if (prefs.getBoolean(DownloadDirMigration.PREF_DONE, false) &&
                    !prefs.getBoolean(DownloadDirMarkerBackfill.PREF_DONE, false)
                ) {
                    val complete = DownloadDirMarkerBackfill(ServiceRegistry.dataModule.downloadDbRepository) { arcid, rootUri ->
                        DownloadDirs.findGalleryDownloadDir(arcid, rootUri)
                    }.run()
                    if (complete) prefs.edit { putBoolean(DownloadDirMarkerBackfill.PREF_DONE, true) }
                }
            } catch (e: Exception) {
                Log.w(TAG, "Download dir migration failed; will retry next boot")
            }
        }
    }

    private fun installAppLockRelock() {
        // Re-prompt the security pattern whenever the whole app returns from
        // background. ProcessLifecycleOwner debounces by ~700 ms, so config
        // changes (rotation), the notification shade, BiometricPrompt, and
        // other transient overlays do NOT fire ON_STOP and therefore do not
        // trigger a spurious lock. BaseActivity / MainActivity consume the flag
        // from onResume and gate on hasPattern() there — keeping the
        // EncryptedSharedPreferences read off the lifecycle hot path.
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStop(owner: LifecycleOwner) {
                AppLockGate.onAppBackgrounded()
            }
        })
    }

    /**
     * Background boot chores: .nomedia upkeep, temp and leftover-file
     * cleanup, and the one-time move of download folders from the
     * app-private path to the user-visible location
     * (KEY_DOWNLOAD_MIGRATION_DONE).
     */
    private fun launchBootHousekeeping() {
        // Do io tasks in background thread
        ServiceRegistry.coroutineModule.ioScope.launch {
            // Usually before the first reader opens: its start() asks for page-cache paths
            // on the main thread, and resolving the cache root reads the disk.
            ReaderPageCache.primeCacheRoot(this@LRReaderApplication)
            // Likewise the two-page pairing store the reader reads as it opens.
            SpreadPairingStore.prime(this@LRReaderApplication)
            PageOrientationStore.prime(this@LRReaderApplication)

            // Check no media file
            try {
                val downloadLocation = DownloadSettings.getDownloadLocation()
                if (DownloadSettings.getMediaScan()) {
                    NoMediaFiles.remove(downloadLocation)
                } else {
                    NoMediaFiles.ensure(downloadLocation)
                }
            } catch (t: Throwable) {
                ExceptionUtils.throwIfFatal(t)
            }

            // Clear temp files
            try {
                clearTempDir()
            } catch (t: Throwable) {
                ExceptionUtils.throwIfFatal(t)
            }

            try {
                AppConfig.purgeLegacyExternalDumpDirs()
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete the legacy external dump dirs", e)
            }

            try {
                com.lanraragi.reader.updater.ApkSigner.purgeInstalledUpdates(this@LRReaderApplication)
            } catch (e: Exception) {
                Log.e(TAG, "Failed to delete installed update APKs", e)
            }

            // Migrate downloads from old app-private path to user-visible location.
            // Skip if a previous run already completed migration successfully.
            if (!Settings.getBoolean(KEY_DOWNLOAD_MIGRATION_DONE, false)) {
                try {
                    val oldBase = File(getExternalFilesDir(null), "download")
                    if (oldBase.exists() && oldBase.isDirectory) {
                        val newBaseFile = DownloadSettings.getDownloadLocation()?.file
                        if (newBaseFile != null) {
                            val children = oldBase.listFiles()
                            if (children != null) {
                                for (child in children) {
                                    if (child.isDirectory) {
                                        val dest = File(newBaseFile, child.name)
                                        if (!dest.exists()) {
                                            if (child.renameTo(dest)) {
                                                Log.i(TAG, "Migrated download dir: " + child.name)
                                            }
                                        }
                                    }
                                }
                            }
                            val remaining = oldBase.list()
                            if (remaining == null || remaining.isEmpty()) {
                                oldBase.delete()
                                Settings.putBoolean(KEY_DOWNLOAD_MIGRATION_DONE, true)
                            }
                            // If remaining dirs exist, do NOT set flag — retry next startup
                        }
                    } else {
                        // oldBase doesn't exist (fresh install or already cleaned up)
                        Settings.putBoolean(KEY_DOWNLOAD_MIGRATION_DONE, true)
                    }
                } catch (t: Exception) {
                    Log.w(TAG, "Download directory migration failed", t)
                }
            }
        }
    }

    /** Publishes an unseen database quarantine for MainActivity's notice (REL-02). IO thread. */
    private fun publishDatabaseResetNotice() {
        try {
            val stamp = com.lanraragi.reader.dao.DatabaseResetNotice.pendingStamp(
                getDatabasePath(com.lanraragi.reader.dao.AppDatabase.DB_NAME),
                Settings.getPreferences(),
            )
            if (stamp != null) AppModule.databaseResetNotice.value = stamp
        } catch (e: SecurityException) {
            Log.e(TAG, "database quarantine scan failed", e)
        }
    }

    private fun clearTempDir() {
        var dir = AppConfig.getTempDir()
        if (dir != null) {
            FileUtils.deleteContent(dir)
        }
        dir = AppConfig.getExternalTempDir()
        if (dir != null) {
            FileUtils.deleteContent(dir)
        }
        // Add .nomedia to external temp dir
        NoMediaFiles.ensure(AppConfig.getExternalTempDir()?.let(::StorageFile))
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        // Rotation, fold/unfold, multi-window: keep reader sampling current (audit C11).
        Image.initialize(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        com.lanraragi.framework.util.MemoryTrim.dispatch(level)
        // The :phoenix process never boots, so ServiceRegistry is not there; it
        // gets onTrimMemory too once PhoenixActivity hides.
        if (initialized && level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            ServiceRegistry.clientModule.clearMemoryCache()
            ServiceRegistry.dataModule.clearArchiveDetailCache()
        }
    }

    private fun debugPrint() {
        object : Runnable {
            override fun run() {
                if (DEBUG_PRINT_NATIVE_MEMORY) {
                    Log.i(
                        TAG, "Native memory: " + FileUtils.humanReadableByteCount(
                            Debug.getNativeHeapAllocatedSize(), false
                        )
                    )
                }
                mainHandler.postDelayed(this, DEBUG_PRINT_INTERVAL)
            }
        }.run()
    }

    // ======== Activity registry ========

    // Every created, not-yet-destroyed activity in creation order, kept by
    // lifecycle callbacks — one registry for recreate() and crash metadata
    // instead of a parallel strong-ref list every BaseActivity subclass had to
    // maintain manually. Weak references, main thread only.
    private val createdActivities = ArrayList<WeakReference<Activity>>()

    private val activityRecorder = object : ActivityLifecycleCallbacks {
        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {
            createdActivities.add(WeakReference(activity))
        }

        override fun onActivityDestroyed(activity: Activity) {
            createdActivities.removeAll { it.get().let { a -> a == null || a === activity } }
        }

        override fun onActivityStarted(activity: Activity) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivityStopped(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    }

    /**
     * The most recently created, not-yet-destroyed activity, or null. Activities
     * that do not extend BaseActivity are included.
     */
    val topActivity: Activity?
        get() = createdActivities.asReversed().firstNotNullOfOrNull { it.get() }

    /** Re-creates every live activity, newest first (theme and language changes). */
    fun recreate() {
        createdActivities.mapNotNull { it.get() }.asReversed().forEach { it.recreate() }
    }

    // ======== Service override for device compatibility ========

    override fun startService(service: Intent): ComponentName? {
        return try {
            super.startService(service)
        } catch (t: Throwable) {
            ExceptionUtils.throwIfFatal(t)
            null
        }
    }

    override fun bindService(service: Intent, conn: ServiceConnection, flags: Int): Boolean {
        return try {
            super.bindService(service, conn, flags)
        } catch (t: Throwable) {
            ExceptionUtils.throwIfFatal(t)
            false
        }
    }

    override fun unbindService(conn: ServiceConnection) {
        try {
            super.unbindService(conn)
        } catch (t: Throwable) {
            ExceptionUtils.throwIfFatal(t)
        }
    }

    // ======== Memory cache (instance method called by AdvancedFragment) ========

    fun clearMemoryCache() {
        ServiceRegistry.clientModule.clearMemoryCache()
        ServiceRegistry.dataModule.clearArchiveDetailCache()
    }

    /**
     * Restart the whole app process ("rebirth") via [ProcessRebirth]: a tiny
     * activity in a separate process kills this one and relaunches the
     * launcher entry in a fresh task. Must be called while the app is in the
     * foreground (background activity starts are blocked); if the relaunch
     * cannot start, the process is still killed.
     *
     * Unlike [recreate] (which only re-creates the live activities), this rebuilds
     * everything bound to the application context at process start — the wrapped
     * locale, GetText's cached resources, notification/service strings — because
     * the fresh process re-runs [attachBaseContext]. Use it for changes an
     * activity recreate cannot pick up, e.g. an in-app language switch.
     */
    fun restart() {
        ProcessRebirth.trigger(this)
    }

    /**
     * Wrap [block] in a [Trace] section so cold-start profiles attribute time
     * to a named slice.
     *
     * Trace is enabled in release as well: `Trace.beginSection` is a thin
     * native call (~microseconds) and the section name is a compile-time
     * `const String`, so no per-call allocation. The win is that
     * **production cold-start profiles in Android Studio Profiler / perfetto
     * also see the named slices**, which is what the basline P2 C6 audit
     * recommendation called for. Restricting to `BuildConfig.DEBUG` would
     * have left release builds as a black box for boot-time analysis.
     */
    private inline fun trace(name: String, block: () -> Unit) {
        Trace.beginSection(name)
        try {
            block()
        } finally {
            Trace.endSection()
        }
    }

    companion object {
        private val TAG = LRReaderApplication::class.java.simpleName

        const val BETA: Boolean = false

        private const val KEY_DOWNLOAD_MIGRATION_DONE = "download_migration_v1_done"
        /** SharedPreferences file of the retired tank-tag outbox, deleted at start. */
        private const val RETIRED_TANK_TAG_OUTBOX_PREFS = "tank_tag_pending"

        private const val DEBUG_PRINT_NATIVE_MEMORY = false
        private const val DEBUG_PRINT_IMAGE_COUNT = false
        private const val DEBUG_PRINT_INTERVAL = 3000L

        @JvmStatic
        lateinit var instance: LRReaderApplication
            private set
    }
}
