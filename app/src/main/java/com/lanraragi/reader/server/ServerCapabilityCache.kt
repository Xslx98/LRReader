package com.lanraragi.reader.server

import com.lanraragi.reader.client.api.data.LRRServerInfo
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-server cache of facts learned from the server, nearly all from
 * `GET /api/info`, so calls the spec says to gate on those facts can avoid
 * firing doomed requests and offline features can honor server configuration.
 *
 * Tracks:
 * - `server_tracks_progress`: when false the server uses clientside progress
 *   tracking and `PUT /archives/{id}/progress/{page}` returns 400 — the spec
 *   explicitly says to check `/api/info` before calling that endpoint. Read by
 *   the progress callers, which pass it to the progress PUTs.
 * - `excluded_namespaces`: tag namespaces the admin excluded from suggestions
 *   and statistics. The server filters `/api/database/stats` only when asked
 *   (`hide_excluded_namespaces`, sent by [LRRDatabaseApi.getTagStats]); this
 *   copy lets the offline reading-stats page apply the same exclusions to
 *   locally stored tag snapshots. Backed by an optional [Store] so the value
 *   survives process death (an `/api/info` round-trip only happens on connect).
 * - `has_password`: whether the server asks for a key at all, which decides
 *   if a key-only feature can run on a profile without one. In-memory only:
 *   unknown means "try it", and a 401 answers that.
 * - the `lastread:` search filter: not from `/api/info` but from a search
 *   the server answered with it (archive.LastReadSearch).
 *   In-memory only.
 *
 * Keyed by base URL so multi-server setups stay correct; the `/api/info`
 * facts are recorded by its server-side callers ([ServerConnector] on
 * connect, excludedNamespaces, tracksProgress).
 */
object ServerCapabilityCache {

    /** Durable backing for facts worth keeping across launches. */
    interface Store {
        fun loadExcludedNamespaces(baseUrl: String): Set<String>?
        fun saveExcludedNamespaces(baseUrl: String, namespaces: Set<String>)

        /** Drops what is kept for [baseUrl] (its profile was deleted). */
        fun forget(baseUrl: String)
    }

    private val tracksProgress = ConcurrentHashMap<String, Boolean>()
    private val hasPassword = ConcurrentHashMap<String, Boolean>()
    private val excludedNamespaces = ConcurrentHashMap<String, Set<String>>()
    private val serverSummaries = ConcurrentHashMap<String, String>()
    private val lastReadFilter: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var store: Store? = null

    /** Installed once at app boot; tests leave it null and stay in-memory. */
    fun attachStore(store: Store?) {
        this.store = store
    }

    /** Single entry point for everything `/api/info` teaches us about [baseUrl]. */
    fun recordServerInfo(baseUrl: String, info: LRRServerInfo) {
        setTracksProgress(baseUrl, info.serverTracksProgress)
        hasPassword[baseUrl] = info.hasPassword
        serverSummaries[baseUrl] = com.lanraragi.reader.diagnostics.Redactor.redact(summarize(info))
        setExcludedNamespaces(baseUrl, info.excludedNamespaces)
    }

    /**
     * One line describing the last `/api/info` seen for [baseUrl] in this process,
     * for the diagnostics bundle (audit 2026-10-04 C06). Leaves out the server
     * name and MOTD, which are user text; null if the server was not contacted.
     */
    fun describeServerInfo(baseUrl: String): String? = serverSummaries[baseUrl]

    internal fun summarize(info: LRRServerInfo): String =
        "version=${info.version} (${info.versionName}), hasPassword=${info.hasPassword}, " +
            "nofun=${info.nofunMode}, debug=${info.debugMode}, resizes=${info.serverResizesImages}, " +
            "tracksProgress=${info.serverTracksProgress}, archivesPerPage=${info.archivesPerPage}, " +
            "excludedNamespaces=${info.excludedNamespaces.size}"

    fun setTracksProgress(baseUrl: String, value: Boolean) {
        tracksProgress[baseUrl] = value
    }

    /**
     * @return whether the server at [baseUrl] tracks reading progress
     *   server-side, or null if no `/api/info` has been observed for it yet
     *   (in which case callers should proceed rather than assume).
     */
    fun tracksProgress(baseUrl: String): Boolean? = tracksProgress[baseUrl]

    /**
     * @return whether the server at [baseUrl] asks for a key, or null if no
     *   `/api/info` has been observed for it in this process.
     */
    fun hasPassword(baseUrl: String): Boolean? = hasPassword[baseUrl]

    /** A search result proved that [baseUrl] has the `lastread:` filter. */
    fun setHasLastReadFilter(baseUrl: String) {
        lastReadFilter.add(baseUrl)
    }

    /** @return whether the server at [baseUrl] is known to have the `lastread:` filter. */
    fun hasLastReadFilter(baseUrl: String): Boolean = baseUrl in lastReadFilter

    /** Normalizes to trimmed lowercase (LANraragi tag namespaces are lowercase). */
    fun setExcludedNamespaces(baseUrl: String, namespaces: Collection<String>) {
        val normalized = namespaces.mapTo(LinkedHashSet()) { it.trim().lowercase() }
        normalized.remove("")
        excludedNamespaces[baseUrl] = normalized
        store?.saveExcludedNamespaces(baseUrl, normalized)
    }

    /**
     * @return the admin-excluded namespaces for [baseUrl] (possibly empty), or
     *   null when no `/api/info` has ever been observed for that server —
     *   neither in this process nor in the attached [Store].
     */
    fun excludedNamespaces(baseUrl: String): Set<String>? =
        excludedNamespaces[baseUrl]
            ?: store?.loadExcludedNamespaces(baseUrl)?.also { excludedNamespaces[baseUrl] = it }

    /** Drops every fact about [baseUrl], persisted ones included (audit SEC-16). */
    fun forget(baseUrl: String) {
        tracksProgress.remove(baseUrl)
        hasPassword.remove(baseUrl)
        serverSummaries.remove(baseUrl)
        excludedNamespaces.remove(baseUrl)
        lastReadFilter.remove(baseUrl)
        store?.forget(baseUrl)
    }

    /** Drops in-memory facts only; an attached [Store] keeps its contents. */
    fun clear() {
        tracksProgress.clear()
        hasPassword.clear()
        serverSummaries.clear()
        excludedNamespaces.clear()
        lastReadFilter.clear()
    }
}
