package com.lanraragi.reader.reading

import android.content.Context
import androidx.core.content.edit

/**
 * Where a tank session starts, reconciling the device's saved global page
 * with the server's tank progress.
 *
 * Every page turned on this device is PUT right away, so the server's value
 * is normally the latest one. But a server value is a SNAPSHOT: a tank
 * detail screen reads it once and keeps it while the user reads on, so the
 * value it hands to the next session is older than this device's own pages.
 * The server has no progress timestamp, so the client stamps both sides:
 * [Server.readAtMillis] is when the server value was fetched, and every page
 * read here records its time ([markPending]). The newer of the two wins.
 * A page whose PUT failed (offline reading) stays "pending" until a later
 * PUT of that page succeeds, and wins meanwhile.
 */
object TankProgress {

    private const val PREFS = "tank_progress_pending"
    private const val READ_PAGE = "read_page:"
    private const val READ_AT = "read_at:"

    /** The server's 1-indexed tank progress ([page1] <= 0: unknown) and when it was fetched. */
    data class Server(val page1: Int, val readAtMillis: Long)

    /** This device's last read page of a tank (0-indexed, < 0: none) and when it was read (0: unknown). */
    data class Local(val page0: Int, val readAtMillis: Long)

    /**
     * Pure decision: the 1-indexed current page, 0 when nothing is known.
     * [pendingPage0] is the unsynced local page (< 0: none); [legacyPage0]
     * the reading-progress store's page (<= 0: none), used only when no
     * server value is known.
     */
    fun resolveCurrent1(local: Local, pendingPage0: Int, server: Server, legacyPage0: Int): Int = when {
        pendingPage0 >= 0 -> pendingPage0 + 1
        local.page0 >= 0 && local.readAtMillis > server.readAtMillis -> local.page0 + 1
        server.page1 > 0 -> server.page1
        local.page0 >= 0 -> local.page0 + 1
        legacyPage0 > 0 -> legacyPage0 + 1
        else -> 0
    }

    /** The 1-indexed current page of [tankId] given what the [server] said; 0 = nothing known. */
    fun current1(context: Context, tankId: String, server: Server): Int = resolveCurrent1(
        lastRead(context, tankId),
        pendingPage0(context, tankId),
        server,
        GalleryProvider2.loadReadingProgress(context, tankId),
    )

    /** The 0-indexed start page for [tankId] given what the [server] said. */
    fun start0(context: Context, tankId: String, server: Server): Int =
        (current1(context, tankId, server) - 1).coerceAtLeast(0)

    /** The page saved locally but not yet accepted by the server, or -1. */
    fun pendingPage0(context: Context, tankId: String): Int =
        prefs(context).getInt(tankId, -1)

    /** This device's last read page of [tankId]. */
    fun lastRead(context: Context, tankId: String): Local {
        val prefs = prefs(context)
        return Local(prefs.getInt(READ_PAGE + tankId, -1), prefs.getLong(READ_AT + tankId, 0L))
    }

    /** [page0] was read on this device at [nowMillis]: remember it, awaiting its server PUT. */
    fun markPending(context: Context, tankId: String, page0: Int, nowMillis: Long = System.currentTimeMillis()) {
        prefs(context).edit {
            putInt(tankId, page0)
            putInt(READ_PAGE + tankId, page0)
            putLong(READ_AT + tankId, nowMillis)
        }
    }

    /** The PUT of [page0] succeeded: clear the marker unless a newer page is pending. */
    fun markSynced(context: Context, tankId: String, page0: Int) {
        val prefs = prefs(context)
        if (prefs.getInt(tankId, -1) == page0) prefs.edit { remove(tankId) }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
