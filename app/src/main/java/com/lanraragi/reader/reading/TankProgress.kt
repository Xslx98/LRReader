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
 * since, and its position beats the stale offline page here. Without a known
 * value (a page left pending by an app version that kept none) nothing can
 * be told apart, and the page stands, as it always did.
 * [TankProgressOutbox] pushes the pending pages whose PUT failed or was
 * orphaned by a dead process.
 *
 * Everything is kept per server profile: tank ids are per server, so the
 * same id on two servers is two tanks. The profile is the tank's source
 * profile ([LocalReadingProgress.sourceProfile]: 0 means the active one).
 * State from before the scoping is adopted by the active profile once, as
 * the old code read it there.
 */
object TankProgress {

    private const val PREFS = "tank_progress_pending"
    private const val SCOPED = "scoped_v1"
    private const val SCOPE_SEP = "/"
    private const val PENDING = ""
    private const val FAILED = "failed:"
    private const val READ_PAGE = "read_page:"
    private const val READ_AT = "read_at:"
    private const val KNOWN = "known:"
    private const val KNOWN_AT = "known_at:"
    private const val SENT_MIN = "sent_min:"
    private const val SENT_MAX = "sent_max:"
    private const val LEGACY_PENDING_URL = "pending_url:"

    /** A pending page this old with no settled PUT was orphaned by a dead process. */
    private const val STUCK_MILLIS = 5 * 60 * 1000L

    /** Every key name but the pending page's (the bare tank id). */
    private val NAMED_KEYS = listOf(FAILED, READ_PAGE, READ_AT, KNOWN, KNOWN_AT, SENT_MIN, SENT_MAX, LEGACY_PENDING_URL)

    /** The server's 1-indexed tank progress ([page1] <= 0: unknown) and when it was fetched (0: never). */
    data class Server(val page1: Int, val readAtMillis: Long)

    /** This device's last read page of a tank (0-indexed, < 0: none) and when it was read (0: unknown). */
    data class Local(val page0: Int, val readAtMillis: Long)

    /** A pending page whose last PUT failed, for [TankProgressOutbox]. */
    data class PendingEntry(val profileId: Long, val tankId: String, val page0: Int)

    /**
     * The server value a fetch of [progress1] at [fetchedAt] stands for. A
     * server that does not track progress ([tracksProgress] false) keeps
     * whatever it held when tracking was turned off: that value says nothing
     * about where anyone is, so it counts as no progress.
     */
    fun fetched(progress1: Int, fetchedAt: Long, tracksProgress: Boolean): Server =
        Server(if (tracksProgress) progress1 else 0, fetchedAt)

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
     * what this device last knew it held ([known1]; null when it never knew,
     * and then nothing contradicts the page), a page this device sent since
     * ([sent1], the 1-indexed pages of PUTs that may have landed with their
     * reply lost), or the pending page itself. Anything else was written by
     * another device or the web reader.
     */
    fun pendingSurvives(pendingPage0: Int, server1: Int, known1: Int?, sent1: IntRange): Boolean =
        known1 == null || server1 == known1 || server1 in sent1 || server1 == pendingPage0 + 1

    /**
     * Pure decision: the fresher of a screen's [snapshot] and the [known]
     * server value (a later fetch or a successful PUT). An outbox fetch that
     * saw another device's page is newer than the screen's snapshot and
     * than this device's last read, so the next session opens there.
     */
    fun newerServer(snapshot: Server, known: Server): Server =
        if (known.readAtMillis > snapshot.readAtMillis) known else snapshot

    /**
     * The 1-indexed current page of [tankId] on [profileId] given what the
     * [server] said; 0 = nothing known. Reconciles the pending page first.
     */
    fun current1(context: Context, profileId: Long, tankId: String, server: Server): Int {
        reconcile(context, profileId, tankId, server)
        val scope = Scope.of(profileId, tankId)
        return resolveCurrent1(
            lastRead(context, profileId, tankId),
            pendingPage0(context, profileId, tankId),
            newerServer(server, known(context, profileId, tankId)),
            LocalReadingProgress.prefs(context).getInt(LocalReadingProgress.key(scope.profileId, tankId), 0),
        )
    }

    /** The 0-indexed start page for [tankId] on [profileId] given what the [server] said. */
    fun start0(context: Context, profileId: Long, tankId: String, server: Server): Int =
        (current1(context, profileId, tankId, server) - 1).coerceAtLeast(0)

    /**
     * Take in a fetched [server] value. When it is newer than what this
     * device last knew, it becomes the known value, and a pending page it
     * contradicts ([pendingSurvives]) is dropped. A value fetched before the
     * known one (a screen's old snapshot) or never fetched (an offline seed,
     * time 0) says nothing new and is ignored.
     */
    fun reconcile(context: Context, profileId: Long, tankId: String, server: Server) {
        if (server.readAtMillis <= 0L) return
        val prefs = prefs(context)
        val s = Scope.of(profileId, tankId)
        if (server.readAtMillis <= prefs.getLong(s.key(KNOWN_AT), 0L)) return
        val server1 = server.page1.coerceAtLeast(0)
        val pending = prefs.getInt(s.key(PENDING), -1)
        val known1 = if (prefs.contains(s.key(KNOWN))) prefs.getInt(s.key(KNOWN), 0) else null
        val survives = pending < 0 || pendingSurvives(pending, server1, known1, sentRange(prefs, s))
        prefs.edit {
            if (!survives) forgetPending(s)
            putInt(s.key(KNOWN), server1)
            putLong(s.key(KNOWN_AT), server.readAtMillis)
        }
    }

    /** The page saved locally but not yet accepted by the server, or -1. */
    fun pendingPage0(context: Context, profileId: Long, tankId: String): Int =
        prefs(context).getInt(Scope.of(profileId, tankId).key(PENDING), -1)

    /**
     * Pending pages for [TankProgressOutbox] to push: those whose last PUT
     * failed, and those read over [STUCK_MILLIS] before [nowMillis] that no
     * PUT ever settled (the process died with it queued or in flight). A
     * live session's fresh page is left to the session's own PUT.
     */
    fun outboxEntries(context: Context, nowMillis: Long = System.currentTimeMillis()): List<PendingEntry> {
        val prefs = prefs(context)
        return prefs.all.mapNotNull { (key, value) ->
            if (value !is Int || value < 0) return@mapNotNull null
            val s = Scope.parse(key, PENDING) ?: return@mapNotNull null
            if (NAMED_KEYS.any { s.tankId.startsWith(it) }) return@mapNotNull null
            val failed = prefs.getBoolean(s.key(FAILED), false)
            val stuck = nowMillis - prefs.getLong(s.key(READ_AT), 0L) > STUCK_MILLIS
            if (failed || stuck) PendingEntry(s.profileId, s.tankId, value) else null
        }
    }

    /** This device's last read page of [tankId] on [profileId]. */
    fun lastRead(context: Context, profileId: Long, tankId: String): Local {
        val prefs = prefs(context)
        val s = Scope.of(profileId, tankId)
        return Local(prefs.getInt(s.key(READ_PAGE), -1), prefs.getLong(s.key(READ_AT), 0L))
    }

    /** The last server value this device saw for [tankId] on [profileId], and when (0: never). */
    fun known(context: Context, profileId: Long, tankId: String): Server {
        val prefs = prefs(context)
        val s = Scope.of(profileId, tankId)
        return Server(prefs.getInt(s.key(KNOWN), 0), prefs.getLong(s.key(KNOWN_AT), 0L))
    }

    /** [page0] was read on this device at [nowMillis]: remember it, awaiting its server PUT. */
    fun markPending(
        context: Context,
        profileId: Long,
        tankId: String,
        page0: Int,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val s = Scope.of(profileId, tankId)
        prefs(context).edit {
            putInt(s.key(PENDING), page0)
            putInt(s.key(READ_PAGE), page0)
            putLong(s.key(READ_AT), nowMillis)
        }
    }

    /**
     * A PUT of [page0] is going out: the server may hold it even if the
     * reply is lost, and the outbox leaves the page to this attempt.
     */
    fun markSending(context: Context, profileId: Long, tankId: String, page0: Int) {
        val prefs = prefs(context)
        val s = Scope.of(profileId, tankId)
        val page1 = page0 + 1
        val sent = sentRange(prefs, s)
        prefs.edit {
            remove(s.key(FAILED))
            if (page1 !in sent) {
                putInt(s.key(SENT_MIN), if (sent.isEmpty()) page1 else minOf(sent.first, page1))
                putInt(s.key(SENT_MAX), if (sent.isEmpty()) page1 else maxOf(sent.last, page1))
            }
        }
    }

    /** A PUT failed: the pending page, if any, is left to [TankProgressOutbox]. */
    fun markFailed(context: Context, profileId: Long, tankId: String) {
        val prefs = prefs(context)
        val s = Scope.of(profileId, tankId)
        if (prefs.getInt(s.key(PENDING), -1) >= 0) prefs.edit { putBoolean(s.key(FAILED), true) }
    }

    /**
     * The PUT of [page0] succeeded at [nowMillis]: the server now holds it,
     * and the pending marker clears unless a newer page is pending.
     */
    fun markSynced(
        context: Context,
        profileId: Long,
        tankId: String,
        page0: Int,
        nowMillis: Long = System.currentTimeMillis(),
    ) {
        val prefs = prefs(context)
        val s = Scope.of(profileId, tankId)
        val clearPending = prefs.getInt(s.key(PENDING), -1) == page0
        val newerThanKnown = nowMillis > prefs.getLong(s.key(KNOWN_AT), 0L)
        if (!clearPending && !newerThanKnown) return
        prefs.edit {
            if (clearPending) forgetPending(s)
            if (newerThanKnown) {
                putInt(s.key(KNOWN), page0 + 1)
                putLong(s.key(KNOWN_AT), nowMillis)
            }
        }
    }

    /** The server refuses [page0] for good (tank or profile gone): stop pushing it. */
    fun dropPending(context: Context, profileId: Long, tankId: String, page0: Int) {
        val prefs = prefs(context)
        val s = Scope.of(profileId, tankId)
        if (page0 < 0 || prefs.getInt(s.key(PENDING), -1) != page0) return
        prefs.edit { forgetPending(s) }
    }

    /** Drops everything kept for [profileId] (the profile was deleted, audit SEC-16). */
    fun removeProfile(context: Context, profileId: Long) {
        val prefs = prefs(context)
        val prefix = "$profileId$SCOPE_SEP"
        val keys = prefs.all.keys.filter { it.startsWith(prefix) }
        if (keys.isNotEmpty()) prefs.edit { keys.forEach { remove(it) } }
    }

    /** One tank on one profile; [profileId] is already the resolved source profile. */
    private class Scope(val profileId: Long, val tankId: String) {
        fun key(name: String) = "$profileId$SCOPE_SEP$name$tankId"

        companion object {
            fun of(profileId: Long, tankId: String) =
                Scope(LocalReadingProgress.sourceProfile(profileId), tankId)

            /** The scope of a key holding [name], or null for any other key. */
            fun parse(key: String, name: String): Scope? {
                val sep = key.indexOf(SCOPE_SEP)
                if (sep <= 0) return null
                val profileId = key.substring(0, sep).toLongOrNull() ?: return null
                val rest = key.substring(sep + 1)
                if (!rest.startsWith(name)) return null
                return Scope(profileId, rest.removePrefix(name))
            }
        }
    }

    private fun SharedPreferences.Editor.forgetPending(s: Scope) {
        remove(s.key(PENDING))
        remove(s.key(FAILED))
        remove(s.key(SENT_MIN))
        remove(s.key(SENT_MAX))
    }

    private fun sentRange(prefs: SharedPreferences, s: Scope): IntRange {
        val min = prefs.getInt(s.key(SENT_MIN), -1)
        return if (min < 0) IntRange.EMPTY else min..prefs.getInt(s.key(SENT_MAX), min)
    }

    private fun prefs(context: Context): SharedPreferences {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(SCOPED, false)) adoptUnscoped(prefs)
        return prefs
    }

    /**
     * Moves state written before the per-profile scoping under the active
     * profile, where the old code read it. A pending page from then was a
     * PUT that had not gone through, so it is marked failed: the outbox
     * pushes it, as the old code re-sent it on the tank's next open.
     */
    private fun adoptUnscoped(prefs: SharedPreferences) {
        val active = LocalReadingProgress.profileId()
        val legacy = prefs.all.filterKeys { it != SCOPED && !it.contains(SCOPE_SEP) }
        prefs.edit {
            for ((key, value) in legacy) {
                remove(key)
                if (key.startsWith(LEGACY_PENDING_URL)) continue
                val scoped = "$active$SCOPE_SEP$key"
                when (value) {
                    is Int -> putInt(scoped, value)
                    is Long -> putLong(scoped, value)
                    else -> Unit
                }
                // The bare tank id holds the pending page; every other key starts with its name.
                val isPendingPage = value is Int && NAMED_KEYS.none { key.startsWith(it) }
                if (isPendingPage) putBoolean("$active$SCOPE_SEP$FAILED$key", true)
            }
            putBoolean(SCOPED, true)
        }
    }

}
