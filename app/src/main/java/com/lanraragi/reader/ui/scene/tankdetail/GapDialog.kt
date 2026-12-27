package com.lanraragi.reader.ui.scene.tankdetail

import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.cover.ArchiveCoverStamps
import com.lanraragi.reader.cover.LRRCacheKeyFactory
import com.lanraragi.reader.tankoubon.TankGaps
import com.lanraragi.reader.ui.collectFlow
import com.lanraragi.reader.ui.scene.tankdetail.GapViewModel.Step
import com.lanraragi.reader.widget.LoadImageView

internal class GapDialog(scene: TankDetailScene, reload: () -> Unit) : DefaultLifecycleObserver {
    private val model = ViewModelProvider(scene)[GapViewModel::class.java]
    private val ctx = scene.requireContext()
    private val inset = (20 * ctx.resources.displayMetrics.density).toInt()
    private var dialog: AlertDialog? = null

    init {
        scene.viewLifecycleOwner.lifecycle.addObserver(this)
        collectFlow(scene.viewLifecycleOwner, model.step) {
            dialog?.dismiss()
            if (it == Step.DONE) reload()
            if (it != Step.CLOSED) dialog = show(it)
        }
    }

    override fun onDestroy(owner: LifecycleOwner) {
        dialog?.dismiss()
        dialog = null
    }

    private fun show(step: Step): AlertDialog {
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(inset, inset / 2, inset, inset / 2)
        }
        val builder = AlertDialog.Builder(ctx).setTitle(R.string.tank_gaps)
            .setView(ScrollView(ctx).apply { addView(body) })
            .setOnCancelListener { model.close() }
        if (step != Step.ADDING) builder.setNegativeButton(android.R.string.cancel) { _, _ -> model.close() }
        if (step == Step.SELECT || step == Step.ERROR) {
            builder.setNeutralButton(R.string.cd_back) { _, _ -> model.step.value = Step.REPORT }
        }
        when (step) {
            Step.REPORT -> report(body)
            Step.SELECT -> {
                candidates(body)
                if (model.choices.isNotEmpty()) builder.setPositiveButton(R.string.add) { _, _ -> model.add() }
            }
            Step.DONE -> {
                body.label(ctx.getString(R.string.gap_present) + " · " + (model.selected.count - model.failures.size))
                if (model.failures.isNotEmpty()) {
                    body.label(ctx.getString(R.string.download_state_failed))
                    model.failures.forEach { body.label(it.title) }
                }
                builder.setNegativeButton(android.R.string.ok) { _, _ -> model.close() }
            }
            Step.ERROR -> body.label(ctx.getString(R.string.lrr_connect_error_check))
            else -> body.addView(ProgressBar(ctx))
        }
        return builder.setCancelable(step != Step.ADDING).show().also {
            it.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = model.selected.isActive
        }
    }

    private fun LinearLayout.label(value: String) {
        addView(TextView(ctx).apply {
            text = value
            setPadding(0, inset / 3, 0, inset / 3)
        })
    }

    private fun TankGaps.Gap.caption() = "$series · $unit $number"

    private fun report(body: LinearLayout) {
        val report = model.report
        body.label(ctx.getString(if (report.gaps.isEmpty()) R.string.gap_none else R.string.gap_missing))
        for (gap in report.gaps) {
            if (model.tank.offline || model.tank.profileId <= 0) body.label(gap.caption())
            else body.addView(Button(ctx, null, android.R.attr.borderlessButtonStyle).apply {
                text = ctx.getString(R.string.download_failure_with_reason, ctx.getString(R.string.search), gap.caption())
                isAllCaps = false
                setOnClickListener { model.search(gap) }
            })
        }
        fun section(label: Int, indexes: List<Int>) {
            if (indexes.isNotEmpty()) {
                body.label(ctx.getString(label) + " · " + indexes.size)
                body.label(indexes.joinToString("\n") { model.tank.members[it].title })
            }
        }
        section(R.string.gap_duplicates, report.duplicates)
        section(R.string.gap_extras, report.extras)
        section(R.string.gap_unknown, report.unknown)
    }

    private fun candidates(body: LinearLayout) {
        body.label(model.tank.name + "\n" + model.gap.caption())
        body.label(ctx.getString(R.string.gap_results))
        if (model.choices.isEmpty()) body.label(ctx.getString(R.string.gallery_list_empty_hit))
        for ((item, artist) in model.choices) {
            val row = LinearLayout(ctx)
            row.addView(LoadImageView(ctx).apply {
                load(LRRCacheKeyFactory.getThumbKey(item.arcid), ArchiveCoverStamps.bust(item.thumbnailUrl, item.arcid))
            }, inset * 2, inset * 3)
            row.addView(CheckBox(ctx).apply {
                text = if (artist.isEmpty()) item.title else item.title + "\n✓ artist:" + artist
                isChecked = model.selected.isSelected(item.arcid)
                setOnCheckedChangeListener { _, checked ->
                    model.selected.setSelected(item.arcid, checked)
                    dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = model.selected.isActive
                }
            }, -1, -2)
            body.addView(row)
        }
    }
}
