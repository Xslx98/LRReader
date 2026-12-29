package com.lanraragi.reader.ui.reader

import android.content.Context
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.withStarted
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.lanraragi.reader.R
import com.lanraragi.reader.dao.BookKey
import com.lanraragi.reader.dao.BookPreferences
import com.lanraragi.reader.reading.DirectionEvidence
import com.lanraragi.reader.settings.ReadingSettings
import com.lanraragi.reader.reading.BookChoice
import com.lanraragi.reader.reading.ReaderLayout
import com.lanraragi.reader.reading.ComicDirection
import com.lanraragi.reader.reading.DirectionLaunch
import com.lanraragi.reader.reading.DirectionRequest
import com.lanraragi.reader.reading.DirectionSession
import com.lanraragi.reader.reading.ReadingDirections.Lookup
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.cancel
import com.lanraragi.reader.reading.DirectionDecision
import com.lanraragi.reader.reading.DirectionSource
import com.lanraragi.reader.reading.ComicType
import com.lanraragi.reader.ServiceRegistry

/** The editor and the quick direction action edit the same book, even in a composite reader. */
internal class ReaderBookSettings(
    private val key: BookKey,
    private val repository: BookPreferences,
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val fields = mutableMapOf<String, Int>()
    @Volatile var collectPages = false
        private set
    private var launchInput: DirectionRequest? = null
    private var automatic: DirectionDecision? = null
    private var revision = 0L
    private var observed: DirectionEvidence? = null
    private var launchMapping: ComicDirection? = null
    var directionSession: DirectionSession? = null
        private set
    fun resolve(base: ReaderLayout): ReaderLayout {
        val direction = directionSession?.direction
        return (if (direction == null) base else base.copy(direction = direction)).resolve(fields)
    }

    fun needsEvidence(mapping: ComicDirection) = mapping.needsEvidence &&
        com.lanraragi.reader.settings.ReadingSettings.KEY_READING_DIRECTION !in fields && BookChoice.from(fields) == BookChoice.AUTO

    fun lookup(mapping: ComicDirection, saved: android.os.Bundle?) = when {
        saved?.getString("origin") == "" -> Lookup.SKIP
        saved != null -> Lookup.RESTORE
        needsEvidence(mapping) -> Lookup.LAUNCH
        else -> Lookup.SKIP
    }

    suspend fun bindDirection(
        request: DirectionRequest, launch: DirectionLaunch, mapping: ComicDirection, saved: android.os.Bundle?,
    ) {
        if (request.key != key || !mapping.enabled) return
        val state = DirectionSession(key, request.token, request.origin, saved)
        if (state.current == null) state.freeze(launch.decide(request, mapping, fields))
        collectPages = needsEvidence(mapping)
        if (collectPages) automatic = state.current
        launchInput = request
        launchMapping = mapping
        directionSession = state
    }

    suspend fun load() {
        suspendRunCatching { repository.read(key) }
            .onSuccess { fields.putAll(it) }
            .onFailure { android.util.Log.e("ReaderBookSettings", "Cannot read book layout", it) }
    }

    internal fun applyFields(values: Map<String, Int?>) {
        for ((field, value) in values) {
            if (value == null) fields.remove(field) else fields[field] = value
        }
        if ("comic_mute" in values) directionSession?.muted = fields["comic_mute"] == 1
        if (ReadingSettings.KEY_READING_DIRECTION in values || "comic_type" in values) {
            launchMapping?.let { mapping ->
                collectPages = needsEvidence(mapping)
                val inherited = if (collectPages && observed == null) automatic else null
                val next = inherited ?: mapping.resolve(fields[ReadingSettings.KEY_READING_DIRECTION], BookChoice.from(fields)) {
                    observed ?: DirectionEvidence(tags = launchInput?.tags().orEmpty())
                }
                directionSession?.reselect(next)
            }
        }
    }

    fun save(values: Map<String, Int?>) {
        if (ReadingSettings.KEY_READING_DIRECTION in values || "comic_type" in values) revision++
        applyFields(values)
        val result = repository.enqueue(key, values)
        scope.launch {
            if (!result.await()) Toast.makeText(context, R.string.book_layout_failed, Toast.LENGTH_LONG).show()
        }
    }

    fun learned(evidence: DirectionEvidence) { observed = evidence }

    fun offer(): Int? = directionSession?.offer(
        ReadingSettings.directionMapping(), observed?.geometry, fields, com.lanraragi.reader.Settings.getPreferences(), true,
    )

    fun follow(apply: () -> Unit) {
        edit(mapOf(ReadingSettings.KEY_READING_DIRECTION to null), apply)
    }

    private fun edit(values: Map<String, Int?>, apply: () -> Unit) {
        val inherits = ReadingSettings.KEY_READING_DIRECTION in values || "comic_type" in values
        val needs = (fields + values)[ReadingSettings.KEY_READING_DIRECTION] == null &&
            ((fields + values)["comic_type"] ?: 0) == 0
        val source = launchInput
        save(values)
        val stamp = revision
        val missing = automatic == null && observed == null
        val follow = inherits && needs
        if (follow && source != null && missing) {
            scope.launch {
                val result = suspendRunCatching {
                    val service = requireNotNull(ServiceRegistry.dataModule.readingDirections)
                    val request = service.request(key, source.archive, source.directory, source.tank)
                    service.launch.decide(request, service.mapping(), emptyMap())
                }.getOrNull()
                if (revision == stamp) {
                    automatic = result
                    result?.let { directionSession?.reselect(it) }
                    apply()
                }
            }
        } else if ("comic_mute" !in values) apply()
    }

    private fun describe(decision: DirectionDecision?): String {
        val type = when (decision?.type) {
            ComicType.ORDINARY -> R.string.direction_ordinary
            ComicType.STRIP -> R.string.direction_strip
            null -> R.string.direction_unknown
        }
        val reason = when (decision?.source) {
            DirectionSource.PIN -> R.string.direction_fixed
            DirectionSource.MANUAL -> R.string.direction_type
            DirectionSource.CATEGORY -> R.string.direction_category
            DirectionSource.TAG -> R.string.direction_tag
            DirectionSource.GEOMETRY -> R.string.direction_geometry
            DirectionSource.BUILT_IN -> R.string.direction_provisional
            else -> R.string.book_inherited
        }
        val label = context.resources.getStringArray(R.array.reading_direction_entries)[decision?.direction ?: 1]
        return listOf(context.getString(type), context.getString(reason), label).joinToString(" · ")
    }

    private suspend fun detect(): String {
        val request = launchInput ?: return describe(null)
        val directions = ServiceRegistry.dataModule.readingDirections ?: return describe(null)
        val result = suspendRunCatching { directions.redetect(request) }.getOrNull() ?: return describe(null)
        observed = result
        val predicted = directions.mapping().resolve { result }
        return describe(predicted) + "\n" + describe(directionSession?.display())
    }

    fun show(apply: () -> Unit, global: (() -> Unit)?, decorate: (AlertDialog) -> Unit) {
        val builder = AlertDialog.Builder(context)
        val base = ReaderLayout.defaults()
        lateinit var editor: BookLayoutEditor
        val effective = base.copy(direction = directionSession?.direction ?: base.direction)
        editor = BookLayoutEditor(builder.context, effective, fields) { changes ->
            edit(changes) {
                if (editor.view.isAttachedToWindow) editor.refreshDirection()
                apply()
            }
        }
        val lifetime = if (com.lanraragi.reader.reading.ReadingDirections.AVAILABLE && directionSession != null) {
            val job = kotlinx.coroutines.SupervisorJob(scope.coroutineContext[kotlinx.coroutines.Job])
            CoroutineScope(scope.coroutineContext + job).also {
                editor.directionControls(
                    { describe(directionSession?.display()) },
                    { resolve(base).direction }, ::detect, it,
                )
            }
        } else null
        if (global != null) builder.setNegativeButton(R.string.book_defaults) { _, _ -> global() }
        val dialog = builder.setTitle(R.string.book_layout)
            .setView(editor.view)
            .setNeutralButton(R.string.book_reset) { _, _ -> editor.reset() }
            .setPositiveButton(android.R.string.ok, null)
            .show()
        if (lifetime != null) dialog.setOnDismissListener { lifetime.cancel() }
        decorate(dialog)
    }
}

/** A visible pane may be paused. Its GL surface resumes separately when it gains focus. */
internal suspend inline fun Lifecycle.attachVisibleReader(crossinline attach: (Boolean) -> Unit) =
    withStarted { attach(currentState == Lifecycle.State.RESUMED) }
