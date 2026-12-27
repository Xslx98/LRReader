package com.lanraragi.reader.ui.reader

import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.lanraragi.reader.dao.QueueCursor
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.reading.GalleryProvider2
import com.lanraragi.reader.reading.LocalReadingProgress
import com.lanraragi.reader.reading.TankGalleryProvider
import com.lanraragi.reader.reading.TankSessionSeed
import com.lanraragi.reader.ui.GalleryActivity
import com.lanraragi.reader.ui.GalleryActivity.Companion.DATA_IN_EVENT
import com.lanraragi.reader.ui.GalleryActivity.Companion.KEY_ACTION
import com.lanraragi.reader.ui.GalleryActivity.Companion.KEY_ARCHIVE
import com.lanraragi.reader.ui.GalleryActivity.Companion.KEY_DOWNLOAD_DIR
import com.lanraragi.reader.ui.GalleryActivity.Companion.KEY_FILENAME
import com.lanraragi.reader.ui.GalleryActivity.Companion.KEY_PAGE
import com.lanraragi.reader.ui.GalleryActivity.Companion.KEY_TANK_SEED

/**
 * What a reader launch opens — a directory, a server archive or a whole
 * tankoubon — and the page it asked for, read from the launch intent or the
 * saved instance state.
 */
class ReaderLaunch {

    var action: String? = null
        private set
    var filename: String? = null
        private set
    var downloadDir: String? = null
        private set
    var archive: Archive? = null

    /**
     * Whole-tank composite session seed ([GalleryActivity.ACTION_TANK]).
     * Mutually exclusive with [archive]: a tank session deliberately has NO
     * per-archive identity, which self-disables every per-archive side
     * channel wired through `archive?.let` (continuation panel, per-archive
     * tank progress sync, stamps, history write, reading-session tracking) —
     * their tank-level replacements live in the provider / later commits.
     */
    var tankSeed: TankSessionSeed? = null
        private set

    /** The page the launch asked for; -1 = use the saved progress. */
    var page = 0
    internal var cursor: QueueCursor? = null
        private set
    internal var shelfOffset: Float? = null
        private set

    /** Reads the launch intent; returns whether its data arrives as a sticky event instead. */
    fun readIntent(intent: Intent): Boolean {
        action = intent.action
        filename = intent.getStringExtra(KEY_FILENAME)
        downloadDir = intent.getStringExtra(KEY_DOWNLOAD_DIR)
        archive = intent.getParcelableExtra(KEY_ARCHIVE)
        tankSeed = intent.getParcelableExtra(KEY_TANK_SEED)
        val onEvent = intent.getBooleanExtra(DATA_IN_EVENT, false)
        page = intent.getIntExtra(KEY_PAGE, -1)
        cursor = QueueCursor.read(intent.getBundleExtra(QueueCursor.KEY), pairingKey())
        shelfOffset = intent.getFloatExtra(QueueCursor.OFFSET, -1f).takeIf { it in 0f..1f }
        return onEvent
    }

    /**
     * Back from saved state, reopening on [currentPage], the page the reader
     * showed. That page is where the reader is, not a page the user picked
     * over the saved progress: the launch's own explicit page (a thumbnail
     * tap) is spent, or the restore would treat the session as navigated and
     * drop the saved scroll position. As in [resumeIntent].
     */
    fun restore(savedInstanceState: Bundle, currentPage: Int, original: Intent? = null) {
        action = savedInstanceState.getString(KEY_ACTION)
        filename = savedInstanceState.getString(KEY_FILENAME)
        downloadDir = savedInstanceState.getString(KEY_DOWNLOAD_DIR)
        archive = savedInstanceState.getParcelable(KEY_ARCHIVE)
        tankSeed = savedInstanceState.getParcelable(KEY_TANK_SEED)
        val origin = QueueCursor.read(original?.getBundleExtra(QueueCursor.KEY), pairingKey())
        val saved = QueueCursor.read(savedInstanceState.getBundle(QueueCursor.KEY), pairingKey())
        cursor = origin?.takeIf { it.token == saved?.token }
        shelfOffset = null
        page = currentPage
    }

    fun save(outState: Bundle) {
        outState.putString(KEY_ACTION, action)
        outState.putString(KEY_FILENAME, filename)
        outState.putString(KEY_DOWNLOAD_DIR, downloadDir)
        archive?.let { outState.putParcelable(KEY_ARCHIVE, it) }
        tankSeed?.let { outState.putParcelable(KEY_TANK_SEED, it) }
        cursor?.let { outState.putBundle(QueueCursor.KEY, it.bundle()) }
        outState.putInt(KEY_PAGE, page)
    }

    /** What the reader's top bar names: the tank, the archive or the directory. */
    fun displayTitle(): String? =
        tankSeed?.tankName ?: archive?.title ?: filename?.trimEnd('/')?.substringAfterLast('/')

    /** Title of the tank member holding global page [page0]; null outside tank sessions. */
    fun tankMemberTitle(provider: GalleryProvider2?, page0: Int): String? {
        val seed = tankSeed ?: return null
        val arcid = (provider as? TankGalleryProvider)?.locateMember(page0)?.first
        return seed.members.firstOrNull { it.arcid == arcid }?.title
    }

    /**
     * Whose two-page pairing the session reads and stores (SpreadPairingStore):
     * the whole tank, never a member; an archive under its source profile;
     * null for a bare directory.
     */
    fun pairingKey(): Pair<Long, String>? =
        tankSeed?.let { it.profileId to it.tankId }
            ?: archive?.let { LocalReadingProgress.sourceProfile(it.serverProfileId) to it.arcid }

    fun createProvider(context: Context): GalleryProvider2? =
        ReaderSessionSetup.createProvider(context, action, filename, downloadDir, archive, tankSeed)

    companion object {
        /** [original] again, opening on [currentPage] — used to resume the reader after the lock screen. */
        fun resumeIntent(context: Context, original: Intent, currentPage: Int): Intent =
            Intent(context, GalleryActivity::class.java).apply {
                action = original.action
                // Preserve action-specific extras (filename / uri / archive),
                // then override KEY_PAGE with the page the user was actually on.
                original.extras?.let { putExtras(it) }
                original.data?.let { data = it }
                putExtra(KEY_PAGE, currentPage)
                // Don't carry over DATA_IN_EVENT — sticky-event consumption
                // already happened on the original launch.
                removeExtra(QueueCursor.OFFSET)
                removeExtra(DATA_IN_EVENT)
            }
    }
}
