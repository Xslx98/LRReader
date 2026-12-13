package com.lanraragi.reader.reading

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.lanraragi.framework.lib.glgallery.GalleryProvider
import com.lanraragi.framework.lib.glgallery.PageRotation

/**
 * What the reader asked for single pages of an archive, kept per
 * `(profileId, arcid)`: the turn it set (a sideways spread straightened or
 * turned by hand) and whether it shows a wide page whole
 * (plan-straighten-sideways-spreads-2026-12 §8). Always keyed by the archive
 * the page belongs to, so a page read alone or inside any tank shows the
 * same. Not backed up; like [SpreadPairingStore], an archive's entry goes
 * only with its profile (a removed download is not a deleted archive).
 *
 * One string per archive, a sorted list of `page0:state` tokens: `r<degrees>`
 * for a turn (`r0` is a turn back to upright, distinct from no turn at all,
 * which follows recognition) and `u` for shown whole, e.g. `6:r270,34:r0u,40:u`.
 * Indices are the archive's pages: if the archive gains or loses pages on the
 * server they shift, as chapters do.
 */
class PageOrientationStore(private val prefs: SharedPreferences) {

    /** One page's state: [rotation] is [GalleryProvider.ROTATION_UNSET] when the reader set no turn. */
    data class Orientation(val rotation: Int, val unsplit: Boolean)

    /** The pages of ([profileId], [arcid]) the reader asked something for, by page0. */
    fun read(profileId: Long, arcid: String): Map<Int, Orientation> =
        synchronized(LOCK) { decode(prefs.getString(key(profileId, arcid), null)) }

    /** Keeps page [page0]'s state; no turn and not whole forgets the page. */
    fun put(profileId: Long, arcid: String, page0: Int, rotation: Int, unsplit: Boolean) {
        if (page0 < 0) return
        synchronized(LOCK) { write(key(profileId, arcid), page0, rotation, unsplit) }
    }

    private fun write(key: String, page0: Int, rotation: Int, unsplit: Boolean) {
        val pages = decode(prefs.getString(key, null)).toMutableMap()
        if (rotation == GalleryProvider.ROTATION_UNSET && !unsplit) {
            if (pages.remove(page0) == null) return
        } else {
            pages[page0] = Orientation(normalized(rotation), unsplit)
        }
        val value = encode(pages)
        prefs.edit { if (value.isEmpty()) remove(key) else putString(key, value) }
    }

    /** Drops every entry of [profileId] (the profile was deleted). */
    fun removeProfile(profileId: Long) {
        val prefix = key(profileId, "")
        synchronized(LOCK) {
            val keys = prefs.all.keys.filter { it.startsWith(prefix) }
            if (keys.isNotEmpty()) prefs.edit { keys.forEach { remove(it) } }
        }
    }

    private fun key(profileId: Long, arcid: String) = "$profileId:$arcid"

    companion object {
        private const val PREFS = "reader_page_orientation"

        // One lock for every instance over the file: each read-modify-write is whole.
        private val LOCK = Any()

        /** No shared instance to hold: the platform keeps one SharedPreferences per file. */
        fun of(context: Context): PageOrientationStore = PageOrientationStore(prefs(context))

        /**
         * Reads the store's file now; call it off the main thread (boot
         * housekeeping). The reader restores a book's pages as it opens.
         */
        fun prime(context: Context) {
            prefs(context).all
        }

        private fun prefs(context: Context): SharedPreferences =
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        private fun normalized(rotation: Int): Int =
            if (rotation == GalleryProvider.ROTATION_UNSET) rotation else PageRotation.normalize(rotation)

        internal fun encode(pages: Map<Int, Orientation>): String =
            pages.toSortedMap().entries.joinToString(",") { (page0, state) ->
                buildString {
                    append(page0).append(':')
                    if (state.rotation != GalleryProvider.ROTATION_UNSET) append('r').append(state.rotation)
                    if (state.unsplit) append('u')
                }
            }

        /** Tolerant: a token it cannot read is skipped, never the whole archive. */
        internal fun decode(value: String?): Map<Int, Orientation> {
            if (value.isNullOrEmpty()) return emptyMap()
            return value.split(',').mapNotNull(::decodeToken).toMap()
        }

        // `page0:state`, state `r<degrees>` and / or `u`; null when unreadable or empty.
        private fun decodeToken(token: String): Pair<Int, Orientation>? {
            val colon = token.indexOf(':')
            val page0 = token.substring(0, maxOf(colon, 0)).toIntOrNull()?.takeIf { it >= 0 } ?: return null
            var state = token.substring(colon + 1)
            val unsplit = state.endsWith('u')
            if (unsplit) state = state.dropLast(1)
            val rotation = when {
                state.isEmpty() -> GalleryProvider.ROTATION_UNSET
                state.startsWith('r') -> state.substring(1).toIntOrNull()
                    ?.takeIf { it % PageRotation.ROTATION_90 == 0 }
                    ?.let(PageRotation::normalize)
                    ?: return null
                else -> return null
            }
            if (rotation == GalleryProvider.ROTATION_UNSET && !unsplit) return null
            return page0 to Orientation(rotation, unsplit)
        }
    }
}
