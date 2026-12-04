package com.lanraragi.reader

import android.content.Context
import com.lanraragi.reader.appwidget.ContinueReadingWidget
import com.lanraragi.reader.cover.CoverCropStore
import com.lanraragi.reader.module.ProfilePurgeListener
import com.lanraragi.reader.reading.ArchiveProgressOutbox
import com.lanraragi.reader.reading.ChapterStore
import com.lanraragi.reader.reading.LocalReadingProgress
import com.lanraragi.reader.reading.SpreadPairingStore
import com.lanraragi.reader.reading.TankProgress
import com.lanraragi.reader.shortcuts.ContinueReadingShortcut
import com.lanraragi.reader.tankoubon.TankCoverChoiceStore
import com.lanraragi.reader.tankoubon.TankRecentStore
import com.lanraragi.reader.tankoubon.TankTagOutbox

/**
 * The one list of per-profile state a profile delete clears (audit SEC-16,
 * C22), registered by [ServiceRegistry.initialize]. Tests that exercise a
 * delete call [registerAll] after `initializeForTest`.
 */
object ProfilePurgeRegistrations {

    fun registerAll(context: Context) {
        val app = context.applicationContext
        val listeners = listOf(
            // Pending writes and per-server records keyed by base URL.
            ProfilePurgeListener { ArchiveProgressOutbox.dropServer(it.baseUrl) },
            ProfilePurgeListener { TankTagOutbox.dropServer(it.baseUrl) },
            // Local reading state keyed by profile id (audit 2026-10-06 C37).
            ProfilePurgeListener { TankProgress.removeProfile(app, it.id) },
            ProfilePurgeListener { LocalReadingProgress.removeProfile(app, it.id) },
            ProfilePurgeListener { ChapterStore.of(app).removeProfile(it.id) },
            ProfilePurgeListener { SpreadPairingStore.of(app).removeProfile(it.id) },
            ProfilePurgeListener { TankCoverChoiceStore.default.removeProfile(it.id) },
            ProfilePurgeListener { TankRecentStore.default.removeProfile(it.id) },
            ProfilePurgeListener { CoverCropStore.default.removeProfile(it.id) },
            // Shell surfaces last, once the history they read is purged: a
            // shortcut to the deleted profile is a dead end (issue #16); the
            // widget re-renders from the surviving profiles (issue #9).
            ProfilePurgeListener { ContinueReadingShortcut.removeIfProfileSafely(it.id) },
            ProfilePurgeListener { ContinueReadingWidget.refreshSafely() },
        )
        listeners.forEach(ServiceRegistry::registerProfilePurgeListener)
    }
}
