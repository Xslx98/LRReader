package com.lanraragi.reader.settings

import android.content.SharedPreferences

/** Use the same preferences monitor for explicit edits and asynchronous first-run decisions. */
internal class DirectionDefaults(private val prefs: SharedPreferences) {
    companion object {
        val session = System.nanoTime()
        private var previous: Int? = null

        fun snapshot(prefs: SharedPreferences) {
            if (previous == null && prefs.contains(ReadingSettings.KEY_READING_DIRECTION)) {
                previous = com.lanraragi.reader.Settings.getIntFromStr(ReadingSettings.KEY_READING_DIRECTION, 1).coerceIn(0, 2)
            }
        }

        fun boot(context: android.content.Context, fresh: Boolean, prefs: SharedPreferences) {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            val virgin = previous == null && info.firstInstallTime > 0 && info.firstInstallTime == info.lastUpdateTime &&
                !prefs.contains("guide_gallery")
            DirectionDefaults(prefs).initialize(fresh, virgin, previous ?: ReadingSettings.getReadingDirection())
        }
    }

    var muted: Boolean
        get() = prefs.getBoolean("direction_muted", false)
        set(value) { prefs.edit().putBoolean("direction_muted", value).apply() }
    var policy: Int
        get() = prefs.getInt("direction_network", 0)
        set(value) { prefs.edit().putInt("direction_network", value).apply() }

    fun ordinary(value: Int) = prefs.edit().putInt("direction_ordinary", value).apply()
    fun strip(value: Int) = prefs.edit().putInt("direction_strip", value).apply()
    fun fallback(value: Int) = prefs.edit().putInt("direction_fallback", value).apply()

    fun initialize(created: Boolean, virgin: Boolean, legacy: Int) = synchronized(prefs) {
        if (!prefs.contains("direction_enabled")) {
            val fresh = created && virgin
            val edit = prefs.edit().putBoolean("direction_enabled", fresh)
            if (!prefs.contains("direction_ordinary")) edit.putInt("direction_ordinary", legacy)
            if (fresh) edit.putBoolean("direction_retired", true)
            edit.apply()
        }
    }

    fun choose(enabled: Boolean) = synchronized(prefs) {
        prefs.edit().putBoolean("direction_enabled", enabled).putBoolean("direction_explicit", true)
            .putBoolean("direction_retired", true).apply()
    }

    fun retire() = prefs.edit().putBoolean("direction_retired", true).apply()

    fun snooze(now: Long) = prefs.edit().putLong("direction_after", now + 604800000L).apply()

    fun card(now: Long, session: Long): Boolean {
        if (prefs.getBoolean("direction_enabled", true) || prefs.getBoolean("direction_retired", false) ||
            now < prefs.getLong("direction_after", 0)
        ) return false
        val count = prefs.getInt("direction_views", 0)
        val same = prefs.getLong("direction_visit", -1) == session
        if (!same && count < 3) {
            prefs.edit().putLong("direction_visit", session).putInt("direction_views", count + 1).apply()
        }
        return same || count < 3
    }
}
