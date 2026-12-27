package com.lanraragi.reader.ui.scene

import android.widget.ArrayAdapter
import androidx.appcompat.widget.AppCompatAutoCompleteTextView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.archive.TagChange
import com.lanraragi.reader.archive.TagOutcome
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.tagtranslation.TagTranslationDatabase
import com.lanraragi.reader.tagtranslation.TagTranslationUtil
import com.lanraragi.reader.ui.collectFlow
import com.lanraragi.reader.ui.scene.BatchTagViewModel.Step

/** The dialog belongs to the view. Only the scene's model survives rotation. */
internal class BatchTagDialog(scene: BaseScene, refresh: () -> Unit) : DefaultLifecycleObserver {
    private val model = ViewModelProvider(scene)[BatchTagViewModel::class.java]
    private val context = scene.requireContext()
    private val translations = if (AppearanceSettings.getShowTagTranslations()) TagTranslationDatabase.getInstance(context) else null
    private var current: AlertDialog? = null

    init {
        scene.viewLifecycleOwner.lifecycle.addObserver(this)
        collectFlow(scene.viewLifecycleOwner, model.step) { step ->
            current?.dismiss()
            if (model.refresh) {
                model.refresh = false
                refresh()
            }
            if (step != Step.CLOSED) {
                if (model.switched()) model.cancel() else current = show(step)
            }
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        current?.dismiss()
        current = null
    }

    private fun show(step: Step): AlertDialog {
        val dialog = AlertDialog.Builder(context).setTitle(R.string.lrr_edit_tags)
            .setOnCancelListener { model.cancel() }
        when (step) {
            Step.EDIT -> return edit(dialog)
            Step.REPORT, Step.PREVIEW -> summary(dialog, step == Step.PREVIEW)
            else -> dialog.setView(ProgressBar(context))
        }
        dialog.setNegativeButton(if (step == Step.REPORT) android.R.string.ok else android.R.string.cancel) { _, _ ->
            model.cancel()
        }
        return dialog.show()
    }

    private fun edit(builder: AlertDialog.Builder): AlertDialog {
        val margin = (24 * context.resources.displayMetrics.density).toInt()
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(margin, margin / 2, margin, 0)
            addView(TextView(context).apply { setText(R.string.tags_help) })
        }
        val remove = field(R.string.tags_remove, model.from) { model.from = it }
        val add = field(R.string.lrr_add_tag, model.to) { model.to = it }
        body.addView(remove)
        body.addView(add)
        val snapshot = model.snapshot
        val failed = snapshot.rows.size - snapshot.readable
        if (failed > 0) body.addView(TextView(context).apply {
            text = context.getString(
                R.string.download_failure_with_reason, context.getString(R.string.download_state_failed), failed.toString(),
            )
        })
        val counts = snapshot.counts.entries.sortedByDescending { it.value }.map { (tag, count) ->
            "$count/${snapshot.readable}   " + TagTranslationUtil.withOriginal(tag, translations)
        }
        body.addView(TextView(context).apply {
            text = counts.joinToString("\n")
            setTextIsSelectable(true)
        })
        val dialog = builder.setView(ScrollView(context).apply { addView(body) })
            .setNegativeButton(android.R.string.cancel) { _, _ -> model.cancel() }
            .setPositiveButton(R.string.tags_preview, null).show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            try {
                model.preview(TagChange(model.from.trim().ifEmpty { null }, model.to.trim().ifEmpty { null }))
            } catch (_: IllegalArgumentException) {
                (if (add.hasFocus()) add else remove).error = context.getString(R.string.tags_invalid)
            }
        }
        return dialog
    }

    private fun field(label: Int, initial: String, update: (String) -> Unit) = object : AppCompatAutoCompleteTextView(context) {
        // The server index and exact wire tags below already filter the suggestions.
        // A second prefix filter over the translated labels would change their indices.
        override fun performFiltering(text: CharSequence?, keyCode: Int) = Unit
    }.apply {
        setHint(label)
        setText(initial)
        isSingleLine = true
        threshold = 1
        var options = emptyList<String>()
        setOnItemClickListener { _, _, index, _ ->
            val raw = options.getOrNull(index) ?: return@setOnItemClickListener
            setText(raw, false)
            setSelection(raw.length)
            dismissDropDown()
        }
        doAfterTextChanged { input ->
            val query = input.toString()
            update(query)
            if (!isPerformingCompletion && query.isNotBlank() && isFocused) {
                val candidates = model.snapshot.counts.keys.filter { it.contains(query, true) }.take(20)
                val matches = if (model.snapshot.profile != com.lanraragi.reader.server.ServerSession.getActiveProfileId()) {
                    emptyList()
                } else ServiceRegistry.clientModule.tagCache.suggest(query).map {
                    if (it.namespace.isNullOrBlank()) it.text else "${it.namespace}:${it.text}"
                }
                options = (candidates + matches).distinct()
                val labels = options.map { TagTranslationUtil.withOriginal(it, translations) }
                setAdapter(ArrayAdapter(context, android.R.layout.simple_dropdown_item_1line, labels))
                if (options.isNotEmpty()) showDropDown()
            }
        }
    }

    private fun summary(builder: AlertDialog.Builder, preview: Boolean) {
        val labels = mapOf(
            TagOutcome.CHANGED to R.string.tags_changed, TagOutcome.UNCHANGED to R.string.tags_same,
            TagOutcome.CONFLICT to R.string.tags_conflict, TagOutcome.FAILED to R.string.download_state_failed,
            TagOutcome.UNSTARTED to R.string.tags_pending,
        )
        val counts = model.results.values.groupingBy { it }.eachCount()
        val text = buildString {
            appendLine(counts.entries.joinToString(" · ") { (result, n) -> context.getString(labels.getValue(result)) + " $n" })
            model.results.forEach { (id, result) ->
                append("\n").appendLine(model.titles[id])
                appendLine(if (result == TagOutcome.CHANGED) model.diff(id) else context.getString(labels.getValue(result)))
            }
        }
        builder.setMessage(text)
        if (preview) {
            builder.setTitle(R.string.tags_preview)
            builder.setNeutralButton(R.string.gallery_gl_fallback_action_close) { _, _ -> model.step.value = Step.EDIT }
            if (TagOutcome.CHANGED in counts) {
                builder.setPositiveButton(R.string.tank_picker_apply) { _, _ -> model.save() }
                return
            }
        }
        val groups = model.retryable
        if (groups.isEmpty()) return
        builder.setPositiveButton(R.string.lrr_retry) { _, _ ->
            if (groups.size == 1) model.retry(groups.single()) else chooseRetry(groups, labels)
        }
    }

    private fun chooseRetry(groups: List<TagOutcome>, labels: Map<TagOutcome, Int>) {
        current = AlertDialog.Builder(context).setTitle(R.string.lrr_retry)
            .setItems(groups.map { context.getString(labels.getValue(it)) }.toTypedArray()) { _, i -> model.retry(groups[i]) }
            .setOnCancelListener { model.cancel() }
            .show()
    }
}
