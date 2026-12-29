package com.lanraragi.reader.reading

import androidx.room.withTransaction
import com.lanraragi.reader.client.api.LRRSearchApi
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.BookKey
import com.lanraragi.reader.dao.DirectionRule
import com.lanraragi.reader.domain.Category
import com.lanraragi.reader.server.ServerConnection
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Immutable membership snapshots. Never use a name as an identifier. */
internal class DirectionRuleIndex(private val db: AppDatabase) {
    private val dao = db.miscDao()
    private class Members(val name: String?, val ids: Set<String>)
    private val generations = java.util.concurrent.atomic.AtomicLong()
    private val snapshots = java.util.concurrent.ConcurrentHashMap<Long, Map<String, Members>>()

    suspend fun list(profile: Long) = dao.directionRules(profile).filter { it.kind != null }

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
        val members = snapshots[key.profile]
        for (row in list(key.profile)) {
            val type = if (row.kind == 2) ComicType.STRIP else ComicType.ORDINARY
            if (!row.category) tags[row.label] = type
            else if (row.verified && members?.get(row.label)?.ids?.contains(key.book) == true) categories[row.label] = type
        }
        return DirectionEvidence(null, DirectionRules(categories, tags), categories.keys)
    }

    fun forget(profile: Long) = synchronized(snapshots) {
        generations.incrementAndGet()
        snapshots.remove(profile)
        Unit
    }

    suspend fun update(profile: Long, categories: List<Category>, fetch: suspend (String) -> Set<String>?) {
        val generation = generations.get()
        val wanted = list(profile).filter { it.category }
        val activeIds = categories.mapNotNullTo(hashSetOf()) { it.id }
        val previous = synchronized(snapshots) {
            snapshots[profile]?.filterKeys { it in activeIds }?.also { snapshots[profile] = it }
        }
        val next = mutableMapOf<String, Members>()
        val epoch = dao.directionState().epoch
        for (row in wanted) {
            val item = categories.singleOrNull { it.id == row.label } ?: continue
            val ids = if (item.isDynamic()) fetch(row.label) else item.archives.toSet()
            val current = ids ?: previous?.get(row.label)?.ids
            if (current != null) next[row.label] = Members(item.name, current)
        }
        currentCoroutineContext().ensureActive()
        db.withTransaction {
            val stale = generations.get() != generation || snapshots[profile] !== previous
            if (stale || dao.directionState().epoch != epoch) return@withTransaction
            val rows = list(profile).filter { it.category }
            if (rows.associate { it.label to it.edited } != wanted.associate { it.label to it.edited }) return@withTransaction
            dao.putDirectionRules(rows.map {
                DirectionRule(profile, true, it.label, it.kind, it.edited, it.label in next)
            })
            if (dao.findProfileById(profile) != null) synchronized(snapshots) {
                if (generations.get() == generation) snapshots[profile] = next
            }
        }
    }

    suspend fun received(conn: ServerConnection, categories: List<Category>, unmetered: () -> Boolean) {
        val profile = conn.profileId
        if (list(profile).none { it.category }) return
        val prefs = com.lanraragi.reader.Settings.getPreferences()
        val marker = "direction_sync/$profile"
        val now = System.currentTimeMillis()
        fun current() = conn == com.lanraragi.reader.server.ServerConnections.active()
        if (!current()) return
        var claimed = false
        update(profile, categories) { id ->
            fun valid() = current() && unmetered()
            if (!claimed && valid()) synchronized(prefs) {
                if (now - prefs.getLong(marker, 0L) >= 86400000L) {
                    prefs.edit().putLong(marker, now).apply()
                    claimed = true
                }
            }
            if (claimed) pages(conn, id, ::valid) else null
        }
    }

    suspend fun refresh(conn: ServerConnection, sync: Boolean): List<Category> {
        fun valid() = conn == com.lanraragi.reader.server.ServerConnections.active()
        check(valid())
        val categories = requireNotNull(com.lanraragi.reader.category.CategoryLibraryService({ conn }).load())
        check(valid())
        if (sync) update(conn.profileId, categories) { pages(conn, it, ::valid) }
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
