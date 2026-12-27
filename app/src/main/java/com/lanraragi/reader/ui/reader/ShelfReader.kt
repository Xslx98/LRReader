package com.lanraragi.reader.ui.reader

import android.app.Activity
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.QueueCursor
import com.lanraragi.reader.dao.QueueStep
import com.lanraragi.reader.dao.ShelfBook
import com.lanraragi.reader.reading.ShelfRoute
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.ui.GalleryOpenHelper
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A queue session belongs to the reader intent, never the last list visited. */
internal class ShelfReader(
    private val activity: Activity,
    private val owner: LifecycleOwner,
    private val fromReader: Boolean = false,
    private val io: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    private val availability: (String, Boolean) -> Unit = { _, _ -> },
) {
    private val store get() = ServiceRegistry.dataModule.historyRepository.shelf
    private var busy = false
    private var dialog: AlertDialog? = null

    private fun valid(profile: Long) = ServerSession.getActiveProfileId() == profile && !activity.isFinishing &&
        owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)

    private fun run(profile: Long, action: suspend () -> Unit) {
        if (busy || !valid(profile) || dialog?.isShowing == true) return
        busy = true
        owner.lifecycleScope.launch {
            try {
                suspendRunCatching { action() }.onFailure {
                    if (valid(profile)) Toast.makeText(activity, R.string.continuation_error, Toast.LENGTH_SHORT).show()
                }
            } finally {
                busy = false
            }
        }
    }

    fun end(cursor: QueueCursor, skip: Set<String> = emptySet()) = run(cursor.profile) {
        val step = withContext(io) { store.resolve(cursor, skip) } ?: return@run
        if (valid(cursor.profile)) panel(cursor, step, skip)
    }

    private fun panel(cursor: QueueCursor, step: QueueStep, skip: Set<String>) {
        val name = step.name?.takeIf { it.isNotEmpty() } ?: activity.getString(R.string.queue_later)
        val builder = AlertDialog.Builder(activity)
            .setTitle("$name · ${step.index}/${step.size}")
            .setNegativeButton(R.string.queue_return) { _, _ -> if (fromReader) activity.finish() }
        val next = step.next
        if (next == null) builder.setMessage(R.string.continuation_end_of_list)
        else builder.setMessage(next.archive.title).setPositiveButton(R.string.continuation_read_next) { d, _ ->
            d.dismiss()
            open(next, cursor.queue, cursor.replay, cursor, skip)
        }
        dialog = builder.show()
    }

    fun open(
        row: ShelfBook, queue: String?, replay: Boolean = false,
        previous: QueueCursor? = null, skip: Set<String> = emptySet(),
    ) = run(row.profile) {
        val cursor = queue?.let { QueueCursor(row.profile, it, row.book, replay) }
        val result = suspendRunCatching { build(row, replay, cursor) }
        if (!valid(row.profile)) return@run
        val anchor = previous ?: cursor
        if (anchor != null) {
            val step = withContext(io) { store.resolve(anchor, skip) } ?: return@run
            if (!current(row, previous, step, skip)) return@run
        }
        if (!valid(row.profile)) return@run
        val intent = result.getOrNull()
        if (intent == null) {
            val gone = result.exceptionOrNull() is ShelfRoute.Missing
            availability(row.book, gone)
            unavailable(row, cursor, previous, skip, gone)
        } else {
            availability(row.book, false)
            if (fromReader) activity.finish()
            activity.startActivity(intent)
        }
    }

    private fun current(row: ShelfBook, previous: QueueCursor?, step: QueueStep, skip: Set<String>): Boolean {
        if (previous == null || step.next?.book == row.book) return true
        if (valid(row.profile)) panel(previous, step, skip)
        return false
    }

    private suspend fun build(row: ShelfBook, replay: Boolean, cursor: QueueCursor?) = withContext(io) {
        val target = ShelfRoute.open(activity, row, replay)
        val intent = target.seed?.let { GalleryOpenHelper.buildTankReadIntent(activity, it, target.page) }
            ?: GalleryOpenHelper.buildReadIntent(activity, target.item, target.page)
        cursor?.let { intent.putExtra(QueueCursor.KEY, it.bundle()) }
        intent.putExtra(QueueCursor.OFFSET, target.fraction)
    }

    private fun unavailable(row: ShelfBook, cursor: QueueCursor?, previous: QueueCursor?, skip: Set<String>, gone: Boolean) {
        val builder = AlertDialog.Builder(activity).setTitle(row.archive.title)
            .setMessage(if (gone) R.string.download_failure_not_found else R.string.error_reading_failed)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.continuation_retry) { d, _ ->
                d.dismiss()
                open(row, cursor?.queue, cursor?.replay == true, previous, skip)
            }
        if (cursor != null) builder.setNeutralButton(R.string.queue_skip) { d, _ ->
            d.dismiss()
            end(previous ?: cursor, skip + row.book)
        }
        dialog = builder.show()
    }
}
