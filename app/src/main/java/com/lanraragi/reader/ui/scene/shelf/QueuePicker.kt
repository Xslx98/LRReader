package com.lanraragi.reader.ui.scene.shelf

import android.content.Context
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.ShelfState
import com.lanraragi.reader.dao.queueIds
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.launch

internal fun ShelfState.label(context: Context, id: String) =
    queues[id]?.name?.takeIf { it.isNotEmpty() } ?: context.getString(R.string.queue_later)

internal fun queueName(context: Context, initial: String, apply: (String) -> Unit) {
    val input = EditText(context).apply {
        setSingleLine()
        setText(initial)
        hint = context.getString(R.string.queue_title)
        selectAll()
    }
    AlertDialog.Builder(context).setTitle(if (initial.isEmpty()) R.string.queue_new else R.string.tank_rename)
        .setView(input).setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.lrr_save) { _, _ -> apply(input.text.toString().trim()) }.show()
}

/** Selection comes from the source rows, even when another server is active. */
internal class QueuePicker(private val context: Context, private val owner: LifecycleOwner) {
    private val data get() = ServiceRegistry.dataModule
    private val store get() = data.historyRepository.shelf

    fun add(items: List<Archive>, done: () -> Unit = {}) {
        val profile = items.firstOrNull()?.serverProfileId ?: return
        if (profile <= 0 || items.any { it.serverProfileId != profile }) return message(R.string.queue_owner)
        owner.lifecycleScope.launch {
            val state = suspendRunCatching { store.read(profile) }
                .onFailure { android.util.Log.e("QueuePicker", "Failed to read queues", it) }.getOrNull()
            val source = data.profileLookupCache.findById(profile)
            if (state == null || source == null) return@launch message(R.string.queue_owner)
            if (!owner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return@launch
            val ids = state.queueIds()
            val labels = ids.map { state.label(context, it) } + context.getString(R.string.queue_new)
            AlertDialog.Builder(context).setTitle(context.getString(R.string.queue_add) + " · " + source.name)
                .setItems(labels.toTypedArray()) { _, i ->
                    if (i < ids.size) save(profile, items, ids[i], null, done)
                    else queueName(context, "") { save(profile, items, null, it, done) }
                }.show()
        }
    }

    private fun save(profile: Long, items: List<Archive>, queue: String?, name: String?, done: () -> Unit) {
        owner.lifecycleScope.launch {
            val ok = suspendRunCatching {
                com.lanraragi.reader.reading.ReadingHistoryService.default.shelfWrite {
                    into(profile, queue, name, null, emptySet(), false, items)
                }
                true
            }.getOrDefault(false)
            message(if (ok) R.string.tank_op_done else R.string.download_state_failed)
            if (ok) done()
        }
    }

    private fun message(text: Int) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
}
