package com.lanraragi.reader.backup

import android.content.SharedPreferences
import kotlinx.coroutines.sync.withLock
import com.lanraragi.reader.dao.AppDatabase
import com.lanraragi.reader.dao.BookField
import com.lanraragi.reader.dao.DirectionRule
import com.lanraragi.reader.reading.DirectionRules
import kotlinx.serialization.json.Json

internal object DirectionBackup {
    private val flags = setOf("direction_enabled", "direction_muted", "direction_retired")
    private val numbers = setOf("direction_ordinary", "direction_strip", "direction_fallback", "direction_network")

    fun export(prefs: SharedPreferences): List<BackupSetting> = prefs.all.mapNotNull { (key, value) ->
        when (key) {
            in flags -> if (value is Boolean) BackupSetting(key, BackupSettings.TYPE_BOOLEAN, value.toString()) else null
            in numbers -> if (value is Int && value in (if (key == "direction_fallback") -1 else 0)..2) {
                BackupSetting(key, BackupSettings.TYPE_INT, value.toString())
            } else null
            else -> null
        }
    }

    fun validate(backup: LrrBackup) {
        require(backup.version in 1..LrrBackup.VERSION)
        if (backup.version < 3) {
            require(backup.directionRules.isEmpty() && backup.bookFields.none { it.field.startsWith("comic_") })
            return
        }
        val ids = backup.profiles.map { it.id }.toSet()
        require(ids.size == backup.profiles.size)
        require(backup.bookFields.size <= 100_000 && backup.directionRules.size <= 10_000)
        val latest = System.currentTimeMillis() + 30L * 86_400_000
        val fields = hashSetOf<Pair<com.lanraragi.reader.dao.BookKey, String>>()
        for (field in backup.bookFields) {
            require(field.profile in ids && field.book.length <= 1024 && field.edited <= latest)
            require(fields.add(com.lanraragi.reader.dao.BookKey(field.profile, field.tank, field.book) to field.field))
            BookField(field.profile, field.tank, field.book, field.field, field.value, field.edited).validate()
        }
        val rules = hashSetOf<Triple<Long, Boolean, String>>()
        for (item in backup.directionRules) {
            require(item.profile > 0 && item.profile in ids && item.edited in 0..latest)
            require(item.kind == null || item.kind in 1..2)
            require(item.label.length in 1..256 && item.label.isNotBlank() && item.label.none { it.isISOControl() })
            require(item.category || (',' !in item.label && DirectionRules.tagKey(item.label) == item.label))
            require(rules.add(Triple(item.profile, item.category, item.label)))
        }
        require(backup.settings.size <= 512 && backup.settings.map { it.key }.toSet().size == backup.settings.size)
        backup.settings.filter { it.key.startsWith("direction_") }.forEach(::checkSetting)
    }

    private fun checkSetting(item: BackupSetting) {
        if (item.key in flags) {
            require(item.type == BackupSettings.TYPE_BOOLEAN && item.value.toBooleanStrictOrNull() != null)
        } else {
            require(item.key in numbers && item.type == BackupSettings.TYPE_INT)
            val follow = item.key == "direction_fallback" && item.value == "-1"
            require(follow || (item.value.length == 1 && item.value[0] in '0'..'2'))
        }
    }

    suspend fun stage(db: AppDatabase, backup: LrrBackup, ids: Map<Long, Long>) {
        val dao = db.miscDao()
        if (backup.version < 3) {
            dao.pendingDirections("legacy")
            return
        }
        val owners = backup.directionRules.mapTo(hashSetOf()) { it.profile }
        backup.bookFields.mapTo(owners) { it.profile }
        require(owners.map { ids.getValue(it) }.toSet().size == owners.size)
        val local = dao.allDirectionRules().associateBy { Triple(it.profile, it.category, it.label) }
        val changes = backup.directionRules.mapNotNull {
            val id = ids.getValue(it.profile)
            val previous = local[Triple(id, it.category, it.label)]
            val deletes = it.edited == previous?.edited && it.kind == null && previous.kind != null
            if (previous == null || it.edited > previous.edited || deletes) {
                DirectionRule(id, it.category, it.label, it.kind, it.edited, false)
            } else null
        }
        dao.putDirectionRules(changes)
        dao.fenceDirectionJobs()
        dao.pendingDirections(Json.encodeToString(backup.settings.filter { it.key.startsWith("direction_") }))
    }

    /** Replayable after a process death between the Room commit and the preferences commit. */
    suspend fun finish(db: AppDatabase, settings: SharedPreferences): Int = db.directionReplay.withLock {
        val dao = db.miscDao()
        val payload = dao.directionState().pending ?: return@withLock 0
        val editor = settings.edit()
        val entries = if (payload == "legacy") {
            if (!settings.contains("direction_enabled") || !settings.getBoolean("direction_explicit", false)) {
                editor.putBoolean("direction_enabled", false)
                val legacy = settings.getString("reading_direction", null)?.toIntOrNull()
                if (legacy != null && legacy in 0..2) editor.putInt("direction_ordinary", legacy)
            }
            emptyList()
        } else Json.decodeFromString<List<BackupSetting>>(payload)
        for (item in entries) {
            checkSetting(item)
            if (item.key == "direction_enabled") editor.putBoolean("direction_explicit", true)
            if (item.key in flags) {
                val preserve = item.key != "direction_enabled" && settings.getBoolean(item.key, false)
                editor.putBoolean(item.key, preserve || item.value.toBooleanStrict())
            } else editor.putInt(item.key, item.value.toInt())
        }
        check(editor.commit()) { "Could not persist direction settings" }
        dao.pendingDirections(null)
        entries.size
    }
}
