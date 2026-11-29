package com.lanraragi.reader.tankoubon

import com.lanraragi.reader.Settings
import com.lanraragi.reader.reading.TankPageMath
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Remembers the cover page the user chose for a tankoubon (spec
 * 2026-09-22-tank-cover §4) so the app can put it back after its own
 * reorders: upstream queues a regeneration job (first member, page 1) after
 * every `PUT /api/tankoubons/{id}` that changes `archives` and after a
 * first-member removal, and has no custom-cover flag to skip it.
 *
 * Small JSON map in SharedPreferences (`tank_cover_choice`), no Room change.
 * The choice is only consulted on the app's OWN writes; server-side changes
 * made elsewhere are never intercepted.
 */
class TankCoverChoiceStore(private val storage: Storage = SettingsStorage) {

    /** Plain string slot; production = [Settings], tests = a map. */
    interface Storage {
        fun read(): String?
        fun write(value: String?)
    }

    @Serializable
    data class Choice(val arcid: String, val page0: Int, val profileId: Long)

    fun get(tankId: String): Choice? = load()[tankId]

    fun put(tankId: String, choice: Choice) {
        val map = load().toMutableMap()
        map[tankId] = choice
        save(map)
    }

    fun remove(tankId: String) {
        val map = load()
        if (tankId !in map) return
        save(map - tankId)
    }

    /** Drops every choice made on [profileId] (the profile was deleted, audit SEC-16). */
    fun removeProfile(profileId: Long) {
        val map = load()
        val kept = map.filterValues { it.profileId != profileId }
        if (kept.size != map.size) save(kept)
    }

    /**
     * Membership changed: a choice whose archive is no longer a member is
     * dropped (the server will regenerate from the new first member).
     * @return the still-valid choice, or null
     */
    fun reconcile(tankId: String, memberIds: Collection<String>): Choice? {
        val choice = get(tankId) ?: return null
        if (choice.arcid in memberIds) return choice
        remove(tankId)
        return null
    }

    /**
     * The global 1-indexed page the remembered choice is with the tank in
     * [memberIds] order ([offsets] = [TankPageMath.pageOffsets] over the same
     * order), for putting it back after a write that regenerates the cover.
     * Null without a choice, or when its archive left (the choice is dropped).
     */
    fun coverPage1(tankId: String, memberIds: List<String>, offsets: List<Int>): Int? {
        val choice = reconcile(tankId, memberIds) ?: return null
        return TankPageMath.globalPage1(offsets, memberIds.indexOf(choice.arcid), choice.page0)
    }

    private fun load(): Map<String, Choice> {
        val raw = storage.read()?.takeIf { it.isNotBlank() } ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, Choice>>(raw) }.getOrDefault(emptyMap())
    }

    private fun save(map: Map<String, Choice>) {
        storage.write(if (map.isEmpty()) null else json.encodeToString(map))
    }

    private object SettingsStorage : Storage {
        override fun read(): String? = Settings.getString(KEY, null)
        override fun write(value: String?) = Settings.putString(KEY, value)
    }

    companion object {
        const val KEY = "tank_cover_choice"

        /** Delay before the second best-effort cover re-apply (upstream's job queue dequeues every ~5 s). */
        const val REAPPLY_DELAY_MS = 6_000L
        private val json = Json { ignoreUnknownKeys = true }

        /** Process-wide instance over [Settings]. */
        val default: TankCoverChoiceStore by lazy { TankCoverChoiceStore() }
    }
}
