package com.lanraragi.reader

import android.content.Context
import com.lanraragi.reader.appwidget.ContinueReadingWidget
import com.lanraragi.reader.cover.CoverCropStore
import com.lanraragi.reader.module.ProfilePurgeListener
import com.lanraragi.reader.reading.ArchiveProgressOutbox
import com.lanraragi.reader.reading.ChapterStore
import com.lanraragi.reader.reading.LocalReadingProgress
import com.lanraragi.reader.reading.ReaderPageCache
import com.lanraragi.reader.reading.PageOrientationStore
import com.lanraragi.reader.reading.SpreadPairingStore
import com.lanraragi.reader.reading.TankProgress
import com.lanraragi.reader.shortcuts.ContinueReadingShortcut
import com.lanraragi.reader.tankoubon.TankCoverChoiceStore
import com.lanraragi.reader.tankoubon.TankRecentStore

/**
 * The one list of per-profile state a profile delete clears (audit SEC-16,
 * C22), registered by [ServiceRegistry.initialize]. Tests that exercise a
 * delete call [registerAll] after `initializeForTest`.
 *
 * Disk caches are cleared here, on delete only: a profile switch keeps them
 * ([ServiceRegistry.clearAllCaches] runs on both). Cover keys are full URLs
 * and reader pages are keyed by arcid, a content hash, so a switch never
 * shows another server's images; wiping them on every switch would only
 * download them again.
 */
object ProfilePurgeRegistrations {

    fun registerAll(context: Context) {
        val app = context.applicationContext
        val listeners = listOf(
            // Pending writes and per-server records keyed by base URL.
            ProfilePurgeListener { ArchiveProgressOutbox.dropServer(it.baseUrl) },
            // Local reading state keyed by profile id (audit 2026-10-06 C37).
            ProfilePurgeListener {
                app.getSharedPreferences("shelf", 0).edit().remove(it.id.toString())
                    .remove("queue.${it.id}").remove("grid.${it.id}").apply()
            },
            ProfilePurgeListener { profile ->
                ServiceRegistry.dataModule.readingDirections?.let {
                    com.lanraragi.reader.settings.DirectionDefaults.purge(Settings.getPreferences(), profile.id)
                    it.rules.forget(profile.id)
                    app.deleteSharedPreferences("direction_index_${profile.id}")
                    it.probes.purge(profile.id)
                    it.store.invalidate()
                    it.launch.invalidate()
                }
            },
            ProfilePurgeListener { TankProgress.removeProfile(app, it.id) },
            ProfilePurgeListener { LocalReadingProgress.removeProfile(app, it.id) },
            ProfilePurgeListener { ChapterStore.of(app).removeProfile(it.id) },
            ProfilePurgeListener { SpreadPairingStore.of(app).removeProfile(it.id) },
            ProfilePurgeListener { PageOrientationStore.of(app).removeProfile(it.id) },
            ProfilePurgeListener { TankCoverChoiceStore.default.removeProfile(it.id) },
            ProfilePurgeListener { TankRecentStore.default.removeProfile(it.id) },
            ProfilePurgeListener { CoverCropStore.default.removeProfile(it.id) },
            // The deleted server's images on disk.
            ProfilePurgeListener { ServiceRegistry.clientModule.clearCoverCaches() },
            ProfilePurgeListener { ReaderPageCache.clearDiskCache(app) },
            ProfilePurgeListener { ServiceRegistry.previews?.clear(it.id) },
            // Shell surfaces last, once the history they read is purged: a
            // shortcut to the deleted profile is a dead end (issue #16); the
            // widget re-renders from the surviving profiles (issue #9).
            ProfilePurgeListener { ContinueReadingShortcut.removeIfProfileSafely(it.id) },
            ProfilePurgeListener { ContinueReadingWidget.refreshSafely() },
        )
        listeners.forEach(ServiceRegistry::registerProfilePurgeListener)
    }
}
