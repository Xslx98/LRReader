package com.lanraragi.reader.reading

import android.os.Bundle
import androidx.core.content.edit
import com.lanraragi.reader.dao.BookKey
import com.lanraragi.reader.settings.ReadingSettings
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.withTimeoutOrNull

/** One frozen decision per actual reader launch, independent of queue navigation. */
internal class DirectionSession(
    val key: BookKey,
    private val token: Long,
    private val origin: String,
    saved: Bundle? = null,
) {
    private val identity = "${key.profile}/${key.tank}/${key.book}"
    private val state = saved?.takeIf {
        token != 0L && token == it.getLong("token") && origin == it.getString("origin") && identity == it.getString("book")
    } ?: Bundle()

    var current: DirectionDecision? = restored()
        private set
    var shown = state.getBoolean("shown")
    var muted = state.getBoolean("muted")
    private var offered = ComicType.entries.getOrNull(state.getInt("offered", -1))
    private var override = state.getInt("selection", -1).takeIf { it in 0..2 }
    val direction get() = override ?: current?.direction

    private fun restored(): DirectionDecision? {
        val source = DirectionSource.entries.getOrNull(state.getInt("source", -1)) ?: return null
        val value = state.getInt("direction", -1).takeIf { it in 0..2 } ?: return null
        return DirectionDecision(value, source, ComicType.entries.getOrNull(state.getInt("type", -1)))
    }

    fun freeze(decision: DirectionDecision) {
        if (current == null) current = decision
    }

    fun reselect(decision: DirectionDecision) {
        current = decision
        override = null
    }

    fun choose(value: Int?) {
        override = value
    }

    fun display(): DirectionDecision? {
        val selected = override ?: return current
        return DirectionDecision(selected, DirectionSource.GEOMETRY, offered)
    }

    fun offer(
        mapping: ComicDirection, trusted: ComicType?, fields: Map<String, Int>,
        prefs: android.content.SharedPreferences, manualAndIdle: Boolean,
    ): Int? {
        val quiet = shown || muted || fields["comic_mute"] == 1 || prefs.getBoolean("direction_muted", false)
        val automatic = mapping.needsEvidence && ReadingSettings.KEY_READING_DIRECTION !in fields &&
            BookChoice.from(fields) == BookChoice.AUTO
        val eligible = manualAndIdle && automatic && !quiet
        if (!eligible || trusted == null) return null
        val target = mapping.resolve { DirectionEvidence(trusted) }.direction
        val stamp = "direction_seen/$identity"
        val fingerprint = trusted.ordinal * 9 + (direction ?: 0) * 3 + target
        if (direction == null || target == direction || prefs.getInt(stamp, -1) == fingerprint) return null
        prefs.edit {
            if (!prefs.contains(stamp)) {
                val slot = prefs.getInt("direction_next", 0)
                val name = "direction_slot/$slot"
                prefs.getString(name, null)?.takeIf { it.startsWith("direction_seen/") }?.let(::remove)
                putString(name, stamp).putInt("direction_next", (slot + 1) % 4096)
            }
            putInt(stamp, fingerprint)
        }
        offered = trusted
        shown = true
        return target
    }

    fun save() = Bundle().apply {
        putLong("token", token)
        putString("origin", origin)
        putString("book", identity)
        putBoolean("shown", shown)
        putBoolean("muted", muted)
        putInt("selection", override ?: -1)
        putInt("offered", offered?.ordinal ?: -1)
        current?.let {
            putInt("direction", it.direction)
            putInt("source", it.source.ordinal)
            putInt("type", it.type?.ordinal ?: -1)
        }
    }

    /** Only optional evidence leaves the calling scope. Never join a blocked storage provider on timeout. */
    suspend fun resolve(
        mapping: ComicDirection,
        fields: Map<String, Int>,
        remaining: Long,
        io: CoroutineScope,
        lookup: suspend () -> DirectionEvidence,
    ): DirectionDecision {
        val pin = fields[ReadingSettings.KEY_READING_DIRECTION]
        val choice = BookChoice.from(fields)
        val early = mapping.resolve(pin, choice) { DirectionEvidence() }
        if (early.source != DirectionSource.FALLBACK || remaining <= 0L) return early
        val pending = io.async { suspendRunCatching { lookup() }.getOrNull() }
        val evidence = try {
            withTimeoutOrNull(remaining.coerceAtMost(100)) { pending.await() }
        } finally {
            pending.cancel()
        }
        return if (evidence == null) early else mapping.resolve { evidence }
    }
}
