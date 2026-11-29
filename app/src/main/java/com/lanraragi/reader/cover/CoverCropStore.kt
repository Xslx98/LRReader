package com.lanraragi.reader.cover

import com.lanraragi.reader.Settings
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Where the app crops a long-strip cover (owner decision 2026-11-29): the
 * server's thumbnail of a long page is a blurry sliver, so [CoverCropFetcher]
 * cuts a card-shaped piece out of the original page instead. The reader's
 * set-as-cover remembers which page and which part was on screen; covers
 * without an entry use page 0 from the top.
 *
 * Small JSON map in SharedPreferences (`archive_cover_crop`), keyed by
 * archive or tank id, no Room change, not in backups (it re-forms on the next
 * set-as-cover). Every write is paired with a cover stamp bump by
 * [CoverWriter], so the cached crop is re-keyed with it.
 */
class CoverCropStore(private val storage: Storage = SettingsStorage) {

    /** Plain string slot; production = [Settings], tests = a field. */
    interface Storage {
        fun read(): String?
        fun write(value: String?)
    }

    /**
     * [page0] is the 0-indexed page that holds the cover (for a tank, a page
     * of the member [com.lanraragi.reader.tankoubon.TankCoverChoiceStore]
     * names); [topFraction] is where the crop starts, as a fraction of that
     * page's height.
     */
    @Serializable
    data class Crop(val page0: Int, val topFraction: Float, val profileId: Long)

    fun get(id: String): Crop? = load()[id]

    fun put(id: String, crop: Crop) {
        val map = load().toMutableMap()
        map[id] = crop
        save(map)
    }

    fun remove(id: String) {
        val map = load()
        if (id !in map) return
        save(map - id)
    }

    /** Drops every crop made on [profileId] (the profile was deleted, audit SEC-16). */
    fun removeProfile(profileId: Long) {
        val map = load()
        val kept = map.filterValues { it.profileId != profileId }
        if (kept.size != map.size) save(kept)
    }

    private fun load(): Map<String, Crop> {
        val raw = storage.read()?.takeIf { it.isNotBlank() } ?: return emptyMap()
        return runCatching { json.decodeFromString<Map<String, Crop>>(raw) }.getOrDefault(emptyMap())
    }

    private fun save(map: Map<String, Crop>) {
        storage.write(if (map.isEmpty()) null else json.encodeToString(map))
    }

    private object SettingsStorage : Storage {
        override fun read(): String? = Settings.getString(KEY, null)
        override fun write(value: String?) = Settings.putString(KEY, value)
    }

    companion object {
        const val KEY = "archive_cover_crop"
        private val json = Json { ignoreUnknownKeys = true }

        /** Process-wide instance over [Settings]. */
        val default: CoverCropStore by lazy { CoverCropStore() }
    }
}
