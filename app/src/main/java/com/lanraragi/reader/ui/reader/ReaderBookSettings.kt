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
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** The editor and the quick direction action edit the same book, even in a composite reader. */
internal class ReaderBookSettings(
    private val key: BookKey,
    private val repository: BookPreferences,
    private val context: Context,
    private val scope: CoroutineScope,
) {
    private val fields = mutableMapOf<String, Int>()
    private var launchInput: DirectionRequest? = null
    private var launchMapping: ComicDirection? = null
    var directionSession: DirectionSession? = null
        private set
    fun resolve(base: ReaderLayout): ReaderLayout {
        val direction = directionSession?.direction
        return (if (direction == null) base else base.copy(direction = direction)).resolve(fields)
    }

    fun needsEvidence(mapping: ComicDirection) = mapping.needsEvidence &&
        com.lanraragi.reader.settings.ReadingSettings.KEY_READING_DIRECTION !in fields && BookChoice.from(fields) == BookChoice.AUTO

    suspend fun bindDirection(
        request: DirectionRequest, launch: DirectionLaunch, mapping: ComicDirection, saved: android.os.Bundle?,
    ) {
        if (request.key != key || !mapping.enabled) return
        val state = DirectionSession(key, request.token, request.origin, saved)
        if (state.current == null) state.freeze(launch.decide(request, mapping, fields))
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
        if (ReadingSettings.KEY_READING_DIRECTION in values || "comic_type" in values) {
            launchMapping?.let { mapping ->
                directionSession?.reselect(mapping.resolve(fields[ReadingSettings.KEY_READING_DIRECTION], BookChoice.from(fields)) {
                    DirectionEvidence(tags = launchInput?.tags().orEmpty())
                })
            }
        }
    }

    fun save(values: Map<String, Int?>) {
        applyFields(values)
        val result = repository.enqueue(key, values)
        scope.launch {
            if (!result.await()) Toast.makeText(context, R.string.book_layout_failed, Toast.LENGTH_LONG).show()
        }
    }

    fun show(apply: () -> Unit, global: () -> Unit, decorate: (AlertDialog) -> Unit) {
        val builder = AlertDialog.Builder(context)
        val editor = BookLayoutEditor(builder.context, ReaderLayout.defaults(), fields) {
            save(it)
            apply()
        }
        val dialog = builder.setTitle(R.string.book_layout)
            .setView(editor.view)
            .setNegativeButton(R.string.book_defaults) { _, _ -> global() }
            .setNeutralButton(R.string.book_reset) { _, _ -> editor.reset() }
            .setPositiveButton(android.R.string.ok, null)
            .show()
        decorate(dialog)
    }
}

/** A visible pane may be paused. Its GL surface resumes separately when it gains focus. */
internal suspend inline fun Lifecycle.attachVisibleReader(crossinline attach: (Boolean) -> Unit) =
    withStarted { attach(currentState == Lifecycle.State.RESUMED) }
