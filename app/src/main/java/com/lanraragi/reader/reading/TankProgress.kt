package com.lanraragi.reader.reading

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit

/**
 * Where a tank session starts, reconciling the device's saved global page
 * with the server's tank progress, and the device's record of tank pages
 * the server has not accepted yet.
 *
 * Every page turned on this device is PUT right away, so the server's value
 * is normally the latest one. But a server value is a SNAPSHOT: a tank
 * detail screen reads it once and keeps it while the user reads on, so the
 * value it hands to the next session is older than this device's own pages.
 * The server has no progress timestamp, so the client stamps both sides:
 * [Server.readAtMillis] is when the server value was fetched, and every page
 * read here records its time ([markPending]). The newer of the two wins.
 *
 * A page whose PUT failed (offline reading) stays "pending" and wins, until
 * a later PUT of that page succeeds ([markSynced]) or the server is seen to
 * have moved on elsewhere ([reconcile]): a freshly fetched server value that
 * is neither the last value this device knew the server held nor a page
 * this device sent means another device or the web reader read the tank
 * since, and its position beats the stale offline page here.
 * [TankProgressOutbox] pushes the pending pages that survive.
 */
object TankProgress {

    private const val PREFS = "tank_progress_pending"
    private const val READ_PAGE = "read_page:"
    private const val READ_AT = "read_at:"
    private const val PENDING_URL = "pending_url:"
    private const val KNOWN = "known:"
    private const val KNOWN_AT = "known_at:"
    private const val SENT_MIN = "sent_min:"
    private const val SENT_MAX = "sent_max:"

    /** The server's 1-indexed tank progress ([page1] <= 0: unknown) and when it was fetched (0: never). */
    data class Server(val page1: Int, val readAtMillis: Long)

    /** This device's last read page of a tank (0-indexed, < 0: none) and when it was read (0: unknown). */
    data class Local(val page0: Int, val readAtMillis: Long)

    /** A pending page whose failed PUT recorded the server it was meant for. */
    data class PendingEntry(val tankId: String, val baseUrl: String, val page0: Int)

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

    /**
     * Pure decision: does the pending [pendingPage0] still stand against a
     * freshly fetched [server1] (0: no progress)? Only when the server holds
     * what this device last knew it held ([known1], 0 when never known), a
     * page this device sent since ([sent1], the 1-indexed pages of PUTs that
     * may have landed with their reply lost), or the pending page itself.
     * Anything else was written by another device or the web reader.
     */
    fun pendingSurvives(pendingPage0: Int, server1: Int, known1: Int, sent1: IntRange): Boolean =
        server1 == known1 || server1 in sent1 || server1 == pendingPage0 + 1

    /**
     * The 1-indexed current page of [tankId] given what the [server] said;
     * 0 = nothing known. Reconciles the pending page against [server] first.
     */
    fun current1(context: Context, tankId: String, server: Server): Int {
        reconcile(context, tankId, server)
        return resolveCurrent1(
            lastRead(context, tankId),
            pendingPage0(context, tankId),
            newerServer(server, known(context, tankId)),
            GalleryProvider2.loadReadingProgress(context, tankId),
        )
    }

    /**
     * Pure decision: the fresher of a screen's [snapshot] and the [known]
     * server value (a later fetch or a successful PUT). An outbox fetch that
     * saw another device's page is newer than the screen's snapshot and
     * than this device's last read, so the next session opens there.
     */
    fun newerServer(snapshot: Server, known: Server): Server =
        if (known.readAtMillis > snapshot.readAtMillis) known else snapshot

    /** The last server value this device saw, and when (0: never). */
    fun known(context: Context, tankId: String): Server {
        val prefs = prefs(context)
        return Server(prefs.getInt(KNOWN + tankId, 0), prefs.getLong(KNOWN_AT + tankId, 0L))
    }

    /** The 0-indexed start page for [tankId] given what the [server] said. */
    fun start0(context: Context, tankId: String, server: Server): Int =
        (current1(context, tankId, server) - 1).coerceAtLeast(0)

    /**
     * Take in a fetched [server] value. When it is newer than what this
     * device last knew, it becomes the known value, and a pending page it
     * contradicts ([pendingSurvives]) is dropped. A value fetched before the
     * known one (a screen's old snapshot) or never fetched (an offline seed,
     * time 0) says nothing new and is ignored.
     */
    fun reconcile(context: Context, tankId: String, server: Server) {
        if (server.readAtMillis <= 0L) return
        val prefs = prefs(context)
        if (server.readAtMillis <= prefs.getLong(KNOWN_AT + tankId, 0L)) return
        val server1 = server.page1.coerceAtLeast(0)
        val pending = prefs.getInt(tankId, -1)
        val survives = pending < 0 ||
            pendingSurvives(pending, server1, prefs.getInt(KNOWN + tankId, 0), sentRange(prefs, tankId))
        prefs.edit {
            if (!survives) forgetPending(tankId)
            putInt(KNOWN + tankId, server1)
            putLong(KNOWN_AT + tankId, server.readAtMillis)
        }
    }

    /** The page saved locally but not yet accepted by the server, or -1. */
    fun pendingPage0(context: Context, tankId: String): Int =
        prefs(context).getInt(tankId, -1)

    /** Pending pages that know their server, for [TankProgressOutbox] to push. */
    fun pendingEntries(context: Context): List<PendingEntry> {
        val prefs = prefs(context)
        return prefs.all.mapNotNull { (key, value) ->
            if (!key.startsWith(PENDING_URL) || value !is String) return@mapNotNull null
            val tankId = key.removePrefix(PENDING_URL)
            val page0 = prefs.getInt(tankId, -1)
            if (page0 >= 0) PendingEntry(tankId, value, page0) else null
        }
    }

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

    /** A PUT of [page0] is going out: the server may hold it even if the reply is lost. */
    fun markSending(context: Context, tankId: String, page0: Int) {
        val prefs = prefs(context)
        val page1 = page0 + 1
        val sent = sentRange(prefs, tankId)
        if (page1 in sent) return
        prefs.edit {
            putInt(SENT_MIN + tankId, if (sent.isEmpty()) page1 else minOf(sent.first, page1))
            putInt(SENT_MAX + tankId, if (sent.isEmpty()) page1 else maxOf(sent.last, page1))
        }
    }

    /** A PUT to [baseUrl] failed: the pending page, if any, is pushed there later. */
    fun markFailed(context: Context, tankId: String, baseUrl: String) {
        val prefs = prefs(context)
        if (prefs.getInt(tankId, -1) >= 0) prefs.edit { putString(PENDING_URL + tankId, baseUrl) }
    }

    /**
     * The PUT of [page0] succeeded at [nowMillis]: the server now holds it,
     * and the pending marker clears unless a newer page is pending.
     */
    fun markSynced(context: Context, tankId: String, page0: Int, nowMillis: Long = System.currentTimeMillis()) {
        val prefs = prefs(context)
        val clearPending = prefs.getInt(tankId, -1) == page0
        val newerThanKnown = nowMillis > prefs.getLong(KNOWN_AT + tankId, 0L)
        if (!clearPending && !newerThanKnown) return
        prefs.edit {
            if (clearPending) forgetPending(tankId)
            if (newerThanKnown) {
                putInt(KNOWN + tankId, page0 + 1)
                putLong(KNOWN_AT + tankId, nowMillis)
            }
        }
    }

    /** The server refuses [page0] for good (tank gone): stop pushing it. */
    fun dropPending(context: Context, tankId: String, page0: Int) {
        val prefs = prefs(context)
        if (page0 < 0 || prefs.getInt(tankId, -1) != page0) return
        prefs.edit { forgetPending(tankId) }
    }

    /** Drops every pending page meant for [baseUrl] (its profile was deleted, audit SEC-16). */
    fun dropServer(context: Context, baseUrl: String) {
        val stale = pendingEntries(context).filter { it.baseUrl == baseUrl }
        if (stale.isEmpty()) return
        prefs(context).edit {
            stale.forEach { forgetPending(it.tankId) }
        }
    }

    private fun SharedPreferences.Editor.forgetPending(tankId: String) {
        remove(tankId)
        remove(PENDING_URL + tankId)
        remove(SENT_MIN + tankId)
        remove(SENT_MAX + tankId)
    }

    private fun sentRange(prefs: SharedPreferences, tankId: String): IntRange {
        val min = prefs.getInt(SENT_MIN + tankId, -1)
        return if (min < 0) IntRange.EMPTY else min..prefs.getInt(SENT_MAX + tankId, min)
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
