package com.lanraragi.reader.ui.scene.download

import android.content.Context
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.download.Damage
import com.lanraragi.reader.download.InspectionReport
import kotlinx.coroutines.launch
import java.text.DateFormat
import java.util.Date

internal class InspectionDialog(
    private val context: Context,
    private val owner: LifecycleOwner,
    rows: List<DownloadInfo>,
    private val permission: () -> Unit,
) {
    private val rows = rows.distinctBy { it.arcid }
    private val service = requireNotNull(ServiceRegistry.inspections)

    fun show() = launch {
        val pending = kotlinx.coroutines.withContext(ServiceRegistry.coroutineModule.ioDispatcher) { service.pending() }
        val builder = AlertDialog.Builder(context)
        if (pending == null) {
            val choices = intArrayOf(R.string.inspect_quick, R.string.inspect_deep, R.string.inspect_reports)
            builder.setTitle(context.getString(R.string.inspect_books) + " (${rows.size})")
                .setItems(choices.map { context.getString(it) }.toTypedArray()) { _, which ->
                    if (which == 2) reports() else start(which == 1)
                }.setNegativeButton(android.R.string.cancel, null).show()
        } else {
            val paused = service.progress.value == null
            val title = if (paused) R.string.inspect_paused else R.string.inspect_books
            val action = if (paused) R.string.download_resume_resume_action else R.string.inspect_pause
            val dialog = builder.setTitle(title).setMessage("${pending.position} / ${pending.targets.size}")
                .setPositiveButton(action) { _, _ ->
                    if (paused) {
                        permission()
                        if (!service.resume()) denied()
                    } else service.pause()
                }
                .setNeutralButton(R.string.inspect_reports) { _, _ -> reports() }
                .setNegativeButton(android.R.string.cancel) { _, _ -> launch { service.cancel() } }
                .show()
            val watch = launch {
                service.progress.collect { progress ->
                    if (progress != null) dialog.setMessage("${progress.position} / ${progress.targets.size}")
                    else if (!paused) dialog.dismiss()
                }
            }
            dialog.setOnDismissListener { watch.cancel() }
        }
    }

    private fun start(deep: Boolean) = launch {
        permission()
        if (!service.start(rows, deep)) denied()
    }

    private fun denied() = Toast.makeText(context, R.string.inspect_denied, Toast.LENGTH_LONG).show()

    private fun reports() = launch {
        val results = service.reports(rows)
        val titles = rows.associate { it.arcid to it.title }
        val labels = results.map {
            val state = if (it.issues.isEmpty()) R.string.inspect_good else reason(it.issues.values.first())
            "${titles[it.target.id]}\n${context.getString(state)}"
        }
        val builder = AlertDialog.Builder(context).setTitle(R.string.inspect_reports)
        if (results.isEmpty()) builder.setMessage(R.string.error_empty)
        else builder.setItems(labels.toTypedArray()) { _, index ->
            val report = results[index]
            detail(titles[report.target.id].orEmpty(), report)
        }
        builder.setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun detail(title: String, report: InspectionReport) {
        val text = buildString {
            appendLine(DateFormat.getDateTimeInstance().format(Date(report.time)))
            appendLine(context.getString(if (report.deep) R.string.inspect_deep else R.string.inspect_quick))
            if (report.expected > 0 && 0 !in report.issues) {
                appendLine("${context.getString(R.string.inspect_passed)}  ${report.expected - report.issues.size} / ${report.expected}")
            }
            when (report.repair) {
                "done" -> appendLine(context.getString(R.string.inspect_repaired))
                "identity" -> appendLine(context.getString(R.string.inspect_identity))
                "failed" -> appendLine(context.getString(R.string.inspect_repair_failed))
            }
            if (report.issues.isEmpty() && report.expected == 0) appendLine(context.getString(R.string.inspect_good))
            for ((damage, entries) in report.issues.entries.groupBy { it.value }) {
                if (!damage.repairable) append(context.getString(R.string.inspect_unverified)).append(" · ")
                append(context.getString(reason(damage)))
                if (entries.first().key > 0) append("  ").append(entries.joinToString { it.key.toString() })
                appendLine()
            }
        }
        val dialog = AlertDialog.Builder(context).setTitle(title).setMessage(text)
        if (report.issues.values.any { it.repairable }) {
            dialog.setNeutralButton(R.string.inspect_repair) { _, _ ->
                AlertDialog.Builder(context).setTitle(title).setMessage(R.string.inspect_confirm)
                    .setNegativeButton(android.R.string.cancel, null)
                    .setPositiveButton(R.string.inspect_repair) { _, _ ->
                        launch {
                            permission()
                            if (!service.repair(report)) denied()
                        }
                    }.show()
            }
        }
        dialog.setPositiveButton(android.R.string.ok, null).show()
    }

    private fun reason(issue: Damage) = when (issue) {
        Damage.IDENTITY -> R.string.inspect_identity
        Damage.BUSY -> R.string.inspect_busy
        Damage.STORAGE -> R.string.inspect_storage
        Damage.AMBIGUOUS -> R.string.inspect_ambiguous
        Damage.UNSUPPORTED -> R.string.inspect_unverified
        Damage.BUDGET -> R.string.inspect_budget
        Damage.MISSING -> R.string.inspect_missing
        Damage.EMPTY, Damage.INVALID -> R.string.download_failure_corrupt
        Damage.DECODE -> R.string.error_decoding_failed
        Damage.MARKED -> R.string.inspect_marked
    }

    private fun launch(block: suspend () -> Unit) =
        owner.lifecycleScope.launch(ServiceRegistry.coroutineModule.exceptionHandler) { block() }
}
