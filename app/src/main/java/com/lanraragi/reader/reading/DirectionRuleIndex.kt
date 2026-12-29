package com.lanraragi.reader.reading

import androidx.room.withTransaction
import kotlinx.coroutines.sync.withLock
import com.lanraragi.reader.client.api.LRRSearchApi
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.BookKey
import com.lanraragi.reader.dao.DirectionRule
import com.lanraragi.reader.domain.Category
import com.lanraragi.reader.server.ServerConnection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Immutable membership snapshots. Never use a name as an identifier. */
internal class DirectionRuleIndex(
    private val db: AppDatabase,
    val owner: (Long) -> String? = { "memory" },
    private val cache: (Long) -> android.content.SharedPreferences? = { null },
) {
    private val dao = db.miscDao()
    private class Members(val name: String?, val ids: Set<String>)
    private val generations = java.util.concurrent.atomic.AtomicLong()
    private val snapshots = java.util.concurrent.ConcurrentHashMap<Long, Map<String, Members>>()

    private val sources = java.util.concurrent.ConcurrentHashMap<Long, String>()
    private val sync = kotlinx.coroutines.sync.Mutex()

    private fun configured(rows: List<DirectionRule>) = rows.filter { it.category }.associateBy { it.label }

    suspend fun list(profile: Long): List<DirectionRule> {
        val rows = dao.directionRules(profile).filter { it.kind != null }
        if (rows.any { it.category }) restore(profile, rows)
        return rows
    }

    private fun restore(profile: Long, rows: List<DirectionRule>) {
        val source = owner(profile) ?: return
        if (sources[profile] == source) return
        val prefs = cache(profile)
        val members = mutableMapOf<String, Members>()
        if (prefs?.getString("owner", null) == source) {
            for (row in rows) {
                if (!row.category || !row.verified) continue
                val ids = prefs.getStringSet("ids/${row.label}", null)
                if (ids != null) members[row.label] = Members(prefs.getString("name/${row.label}", null), ids)
            }
        }
        synchronized(snapshots) {
            if (owner(profile) == source && sources[profile] != source) {
                snapshots[profile] = members
                sources[profile] = source
            }
        }
    }

    private fun persist(profile: Long, source: String, members: Map<String, Members>) {
        val editor = cache(profile)?.edit()?.clear()?.putString("owner", source) ?: return
        for ((label, data) in members) editor.putString("name/$label", data.name).putStringSet("ids/$label", data.ids)
        editor.apply()
    }

    suspend fun edit(profile: Long, category: Boolean, input: String, kind: Int?, expected: Long?) {
        val label = if (category) input else requireNotNull(DirectionRules.tagKey(input))
        require(label.isNotBlank() && label.length <= 256 && label.none { it.isISOControl() })
        require(category || ',' !in label)
        require(kind == null || kind in 1..2)
        db.withTransaction {
            val previous = dao.directionRules(profile).find { it.category == category && it.label == label }
            require(previous?.takeIf { it.kind != null }?.edited == expected)
            val edited = maxOf(System.currentTimeMillis(), (previous?.edited ?: 0) + 1)
            val verified = !category || previous?.verified == true && expected != null
            dao.putDirectionRules(listOf(DirectionRule(profile, category, label, kind, edited, verified)))
        }
    }

    fun name(profile: Long, id: String) = snapshots[profile]?.get(id)?.name

    fun size(profile: Long, id: String) = snapshots[profile]?.get(id)?.ids?.size

    suspend fun input(key: BookKey, geometry: ComicType?): DirectionEvidence {
        if (geometry != null) return DirectionEvidence(geometry)
        val categories = mutableMapOf<String, ComicType>()
        val tags = mutableMapOf<String, ComicType>()
        val rows = list(key.profile)
        val source = owner(key.profile)
        val members = synchronized(snapshots) {
            snapshots[key.profile]?.takeIf { source != null && sources[key.profile] == source }
        }
        for (row in rows) {
            val type = if (row.kind == 2) ComicType.STRIP else ComicType.ORDINARY
            if (!row.category) tags[row.label] = type
            else if (row.verified && members?.get(row.label)?.ids?.contains(key.book) == true) categories[row.label] = type
        }
        return DirectionEvidence(null, DirectionRules(categories, tags), categories.keys)
    }

    fun forget(profile: Long) = synchronized(snapshots) {
        generations.incrementAndGet()
        cache(profile)?.edit()?.clear()?.apply()
        sources.remove(profile)
        snapshots.remove(profile)
        Unit
    }

    private fun prune(profile: Long, source: String, categories: List<Category>) = synchronized(snapshots) {
        if (sources[profile] != source) return@synchronized null
        val active = categories.mapNotNullTo(hashSetOf()) { it.id }
        val old = snapshots[profile]
        old?.filterKeys { it in active }?.also {
            snapshots[profile] = it
            if (it.size < old.size) persist(profile, source, it)
        }
    }

    private fun unchanged(rows: Map<String, DirectionRule>, wanted: Map<String, DirectionRule>) =
        rows.size == wanted.size && rows.all { (id, row) -> wanted[id]?.edited == row.edited }

    suspend fun update(
        profile: Long, categories: List<Category>, source: String? = owner(profile), fetch: suspend (String) -> Set<String>?,
    ) = sync.withLock {
        if (source == null || source != owner(profile)) return@withLock
        val generation = generations.get()
        val wanted = configured(list(profile))
        val previous = prune(profile, source, categories)
        fun stale() = generations.get() != generation || snapshots[profile] !== previous || source != owner(profile)
        val next = mutableMapOf<String, Members>()
        val epoch = dao.directionState().epoch
        for (row in wanted.values) {
            val item = categories.singleOrNull { it.id == row.label } ?: continue
            val ids = if (item.isDynamic()) fetch(row.label) else item.archives.toSet()
            val current = ids ?: previous?.get(row.label)?.ids
            if (current != null) next[row.label] = Members(item.name, current)
        }
        currentCoroutineContext().ensureActive()
        db.withTransaction {
            if (stale() || dao.directionState().epoch != epoch) return@withTransaction
            val rows = configured(list(profile))
            if (!unchanged(rows, wanted)) return@withTransaction
            dao.putDirectionRules(rows.values.map {
                DirectionRule(profile, true, it.label, it.kind, it.edited, it.label in next)
            })
            if (dao.findProfileById(profile) != null) synchronized(snapshots) {
                if (!stale() && sources[profile] == source) snapshots[profile] = next
            }
        }
        synchronized(snapshots) {
            if (snapshots[profile] === next) persist(profile, source, next)
        }
    }

    suspend fun received(conn: ServerConnection, source: String, categories: List<Category>, unmetered: () -> Boolean) {
        val profile = conn.profileId
        if (list(profile).none { it.category }) return
        val prefs = com.lanraragi.reader.Settings.getPreferences()
        val marker = "direction_sync/$profile"
        val identity = "direction_owner/$profile"
        val now = System.currentTimeMillis()
        fun current() = source == owner(profile) && conn == com.lanraragi.reader.server.ServerConnections.active()
        if (!current()) return
        var claimed = false
        update(profile, categories, source) { id ->
            fun valid() = current() && unmetered()
            if (!claimed && valid()) synchronized(prefs) {
                if (prefs.getString(identity, null) != source || now - prefs.getLong(marker, 0L) >= 86400000L) {
                    prefs.edit().putString(identity, source).putLong(marker, now).apply()
                    claimed = true
                }
            }
            if (claimed) pages(conn, id, ::valid) else null
        }
    }

    suspend fun refresh(conn: ServerConnection, sync: Boolean): List<Category> {
        val source = owner(conn.profileId)
        fun valid() = source == owner(conn.profileId) && conn == com.lanraragi.reader.server.ServerConnections.active()
        check(valid())
        val categories = requireNotNull(com.lanraragi.reader.category.CategoryLibraryService({ conn }).load())
        check(valid())
        if (sync) update(conn.profileId, categories, source) { pages(conn, it, ::valid) }
        return categories
    }

    suspend fun pages(conn: ServerConnection, id: String, permitted: () -> Boolean): Set<String> {
        val ids = mutableSetOf<String>()
        var total: Int? = null
        do {
            currentCoroutineContext().ensureActive()
            check(permitted())
            val page = LRRSearchApi.searchArchives(conn.client, conn.baseUrl, null, id, ids.size, null, null, false)
            total = total ?: page.recordsFiltered
            check(total == page.recordsFiltered && total in 0..100000)
            check(page.data.isNotEmpty() || total == 0)
            for (archive in page.data) check(archive.arcid.isNotBlank() && ids.add(archive.arcid))
        } while (ids.size < total)
        check(ids.size == total && permitted())
        return ids
    }
}
