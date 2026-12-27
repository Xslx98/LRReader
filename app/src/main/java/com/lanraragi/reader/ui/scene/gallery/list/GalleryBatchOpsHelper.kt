package com.lanraragi.reader.ui.scene.gallery.list

import com.lanraragi.reader.archive.BatchOp
import android.app.Activity
import android.os.CountDownTimer
import android.view.View
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R
import com.lanraragi.reader.download.DownloadManager
import com.lanraragi.reader.settings.PrivacySettings
import com.lanraragi.reader.ui.scene.BatchBarAnimator
import com.lanraragi.reader.ui.scene.gallery.detail.CategoryDialogHelper
import com.lanraragi.reader.ui.scene.gallery.detail.TankoubonDialogHelper
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.server.TankoubonSupportGate
import com.lanraragi.reader.domain.Archive

/**
 * Drives the bottom batch action bar shown while the gallery list is in
 * multi-select mode: select-all, batch download / add-to-category /
 * clear-new / delete, the selected-count label, and run progress.
 *
 * The Scene owns the flow subscriptions ([onBatchProgress] / [onBatchResult]
 * are delegated in from view-lifecycle-scoped collectors) and the
 * [com.lanraragi.reader.ui.scene.ListMultiSelectHelper] callbacks
 * ([onModeChanged] / [onCheckedChanged]).
 *
 * While a batch is running the four operation buttons are disabled and the
 * bar stays visible — even after choice mode exits — until the run finishes.
 */
internal class GalleryBatchOpsHelper(
    /** The floating batch card itself (exposed for the merge animation's geometry). */
    val bar: View,
    private val callback: Callback,
) {

    interface Callback {
        val activity: Activity?
        val viewModel: GalleryListViewModel
        val downloadManager: DownloadManager
        fun selectedArchives(): List<Archive>
        fun activeProfileId(): Long
        fun isSelectionActive(): Boolean
        fun exitSelection()
        fun checkAllSelection()
        fun refreshList()
        fun showTip(message: String)

        /** Asks for POST_NOTIFICATIONS before the batch starts downloads. */
        fun requestNotificationPermissionForDownloads()

        /** Snackbar with one action (used for the post-merge "Open" affordance). */
        fun showTipWithAction(message: String, actionText: String, action: () -> Unit)

        /**
         * Plays the merge-into-tankoubon choreography for [succeeded] and
         * invokes [onDone] when the list is settled (at once when there is
         * nothing to animate). Feedback for the batch waits for it.
         */
        fun animateTankMerge(
            op: BatchOp.AddToTankoubon,
            succeeded: List<String>,
            onDone: () -> Unit,
        )

        /** Pushes the tank's member-management scene. */
        fun openTankoubon(tankId: String, tankName: String)

        /** The list shows tanks only: Download / Sort / Delete act on tanks. */
        fun isTankMode(): Boolean = false
        fun addToQueue() {}
        fun editTags() {}
    }

    private val countView: TextView = bar.findViewById(R.id.batch_count)
    private val selectAllView: View = bar.findViewById(R.id.batch_select_all)
    private val dividerView: View = bar.findViewById(R.id.batch_divider)
    private val progressView: ProgressBar = bar.findViewById(R.id.batch_progress)
    private val downloadButton: TextView = bar.findViewById(R.id.batch_download)
    private val categoryButton: TextView = bar.findViewById(R.id.batch_category)
    private val tankoubonButton: TextView = bar.findViewById(R.id.batch_tankoubon)
    private val clearNewButton: TextView = bar.findViewById(R.id.batch_clear_new)
    private val deleteButton: TextView = bar.findViewById(R.id.batch_delete)
    private val tankSortButton: TextView = bar.findViewById(R.id.batch_tank_sort)

    /** Last count reported by the selection helper; restored after a run ends. */
    private var selectedCount = 0

    /** The Tank action, the merge animation's fallback landing spot. */
    val tankButton: View get() = tankoubonButton

    init {
        selectAllView.setOnClickListener { callback.checkAllSelection() }
        downloadButton.setOnClickListener { onDownloadClick() }
        categoryButton.setOnClickListener { onCategoryClick() }
        tankoubonButton.setOnClickListener { onTankoubonClick() }
        deleteButton.visibility = View.GONE
        clearNewButton.setText(R.string.batch_more)
        clearNewButton.setCompoundDrawablesRelativeWithIntrinsicBounds(0, R.drawable.v_dots_vertical_x24, 0, 0)
        clearNewButton.setOnClickListener { showMore() }
        tankSortButton.setOnClickListener { onTankSortClick() }
        if (callback.isTankMode()) {
            for (archiveOnly in listOf(categoryButton, tankoubonButton)) {
                archiveOnly.visibility = View.GONE
            }
            tankSortButton.visibility = View.VISIBLE
        } else {
            // Hidden entirely on servers already proven pre-0.9.8; UNKNOWN keeps
            // it visible and the first failed call flips the gate + toasts.
            tankoubonButton.visibility =
                if (TankoubonSupportGate.isUnsupported(ServerConnections.active()?.baseUrl.orEmpty())) View.GONE
                else View.VISIBLE
        }
    }

    // ─── ListMultiSelectHelper callbacks ─────────────────────────────────

    fun onModeChanged(active: Boolean) {
        if (active) {
            BatchBarAnimator.show(bar)
        } else if (!isRunning()) {
            BatchBarAnimator.hide(bar)
        }
        // else: a batch is in flight — keep the bar visible showing progress
        // until onBatchProgress(null) ends the run.
    }

    fun onCheckedChanged(count: Int) {
        selectedCount = count
        if (!isRunning()) {
            countView.text =
                bar.resources.getQuantityString(R.plurals.batch_selected_count, count, count)
        }
    }

    // ─── ViewModel flow delegates (view-lifecycle-scoped in the Scene) ───

    fun onBatchProgress(progress: Pair<Int, Int>?) {
        setOpButtonsEnabled(progress == null)
        if (progress != null) {
            BatchBarAnimator.show(bar)
            countView.text =
                bar.context.getString(R.string.batch_running, progress.first, progress.second)
            selectAllView.visibility = View.INVISIBLE
            dividerView.visibility = View.GONE
            progressView.visibility = View.VISIBLE
            progressView.max = progress.second
            progressView.progress = progress.first
        } else {
            selectAllView.visibility = View.VISIBLE
            progressView.visibility = View.GONE
            dividerView.visibility = View.VISIBLE
            if (callback.isSelectionActive()) {
                countView.text = bar.resources.getQuantityString(
                    R.plurals.batch_selected_count, selectedCount, selectedCount
                )
            } else {
                BatchBarAnimator.hide(bar)
            }
        }
    }

    fun onBatchResult(result: GalleryListViewModel.BatchResult) {
        val op = result.op
        if (op is BatchOp.AddToTankoubon && result.succeeded.isNotEmpty()) {
            // The list first shows the archives merging into the tank; the
            // Snackbar (with "Open") or the failure dialog follows the animation.
            callback.animateTankMerge(op, result.succeeded) { showFeedback(result) }
            return
        }
        showFeedback(result)
    }

    private fun showFeedback(result: GalleryListViewModel.BatchResult) {
        val activity = callback.activity ?: return
        val tip = BatchFeedbackPresenter.tipFor(result)
        if (tip != null) {
            val tipText = when (tip) {
                is BatchFeedbackPresenter.Tip.Plural ->
                    activity.resources.getQuantityString(tip.textRes, tip.count, tip.count)
                is BatchFeedbackPresenter.Tip.QueuedWithLocal -> activity.getString(
                    R.string.batch_download_queued_some_local, tip.queued, tip.alreadyLocal
                )
                is BatchFeedbackPresenter.Tip.AddedWithExisting -> activity.getString(
                    R.string.batch_tank_added_some_members, tip.added, tip.alreadyMembers
                )
            }
            val text = if (result.tankSorted) activity.getString(R.string.tank_feedback_sorted, tipText) else tipText
            val op = result.op
            if (op is BatchOp.AddToTankoubon) {
                callback.showTipWithAction(text, activity.getString(R.string.tank_merge_open)) {
                    callback.openTankoubon(op.tankId, op.tankName)
                }
            } else if (op == BatchOp.SortTanks && result.tankUndoOrders.isNotEmpty()) {
                val profileId = callback.activeProfileId()
                callback.showTipWithAction(text, activity.getString(R.string.tank_undo)) {
                    callback.viewModel.restoreTankOrders(result.tankUndoOrders, profileId)
                }
            } else {
                callback.showTip(text)
            }
        } else {
            BatchFeedbackPresenter.dialogFor(result)?.let { showFailureDialog(activity, it) }
        }

        if (result.op == BatchOp.ClearNew ||
            result.op == BatchOp.DeleteTanks
        ) {
            // NEW badges render from server data; reload so they disappear.
            // A deleted tank's row already fell out via archiveDeletedEvent,
            // but its members come back as standalone rows only on a reload.
            callback.refreshList()
        }
        // DeleteArchives rows already fall out via AppEventBus.archiveDeletedEvent.
    }

    /**
     * Failure-only detail dialog: quantified op-specific title, a summary line
     * and one structured row per failed archive (title + reason).
     */
    private fun showFailureDialog(activity: Activity, spec: BatchFeedbackPresenter.FailureDialog) {
        val inflater = activity.layoutInflater
        val content = inflater.inflate(R.layout.dialog_batch_failures, null, false)
        content.findViewById<TextView>(R.id.batch_fail_summary).text =
            activity.getString(R.string.batch_fail_summary, spec.succeededCount, spec.failedCount)
        val list = content.findViewById<LinearLayout>(R.id.batch_fail_list)
        spec.failures.forEach { failure ->
            val row = inflater.inflate(R.layout.item_batch_failure, list, false)
            row.findViewById<TextView>(R.id.batch_fail_item_title).text = failure.title
            row.findViewById<TextView>(R.id.batch_fail_item_reason).text = failure.reason
            list.addView(row)
        }
        AlertDialog.Builder(activity)
            .setTitle(
                activity.resources.getQuantityString(spec.titleRes, spec.failedCount, spec.failedCount)
            )
            .setView(content)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }

    // ─── Operations ──────────────────────────────────────────────────────

    private fun onDownloadClick() {
        val selected = takeSelection() ?: return
        callback.requestNotificationPermissionForDownloads()
        if (callback.isTankMode()) {
            runAndExit(BatchOp.DownloadTanks, selected)
            return
        }
        callback.viewModel.runBatchDownload(selected, callback.downloadManager)
        callback.exitSelection()
    }

    private fun onCategoryClick() {
        // Capture the selection now: the picker is async (network load) and
        // may outlive selection changes. Selection is exited only once a
        // category is actually picked — cancelling the picker (or the
        // no-static-categories path) keeps it, matching delete's cancel path.
        val selected = takeSelection() ?: return
        CategoryDialogHelper.pickStaticCategory(
            callback.activity, callback.activeProfileId()
        ) { categoryId ->
            callback.viewModel.runBatch(
                BatchOp.AddToCategory(categoryId), selected
            )
            callback.exitSelection()
        }
    }

    private fun onTankoubonClick() {
        // Same capture semantics as onCategoryClick: selection is taken now,
        // exited only once a tank is actually picked.
        val selected = takeSelection() ?: return
        TankoubonDialogHelper.pickTankoubon(
            callback.activity, callback.activeProfileId(), selected.map { it.arcid }, selected.map { it.title }
        ) { tank ->
            callback.viewModel.runBatch(
                BatchOp.AddToTankoubon(
                    tankId = tank.id,
                    wasEmpty = tank.archives.isEmpty(),
                    tankName = tank.name,
                    knownMembers = tank.archives.toSet(),
                ),
                selected
            )
            callback.exitSelection()
        }
    }

    private fun onTankSortClick() {
        val selected = takeSelection() ?: return
        runAndExit(BatchOp.SortTanks, selected)
    }

    private fun runAndExit(op: BatchOp, selected: List<Archive>) {
        callback.viewModel.runBatch(op, selected)
        callback.exitSelection()
    }

    private fun showMore() {
        val menu = androidx.appcompat.widget.PopupMenu(bar.context, clearNewButton)
        menu.menu.add(R.string.queue_add).setOnMenuItemClickListener { callback.addToQueue(); true }
        menu.menu.add(R.string.lrr_edit_tags).setOnMenuItemClickListener { callback.editTags(); true }
        if (!callback.isTankMode()) {
            menu.menu.add(R.string.batch_clear_new).setOnMenuItemClickListener { onClearNewClick(); true }
        }
        menu.menu.add(R.string.batch_delete).setOnMenuItemClickListener { onDeleteClick(); true }
        menu.show()
    }

    private fun onClearNewClick() {
        val selected = takeSelection() ?: return
        callback.viewModel.runBatch(BatchOp.ClearNew, selected)
        callback.exitSelection()
    }

    private fun onDeleteClick() {
        // Capture before the confirm dialog: selection may change under it.
        val selected = takeSelection() ?: return
        val activity = callback.activity ?: return
        showDeleteConfirmDialog(activity, selected)
    }

    /**
     * Two-stage destructive confirm mirroring
     * [com.lanraragi.reader.ui.scene.gallery.detail.DeleteArchiveHelper]: red
     * positive button, initially disabled behind a countdown (skippable via
     * [PrivacySettings.getDeleteConfirmCountdown]). The timer is held so early
     * dismissal (cancel / back / teardown) cancels it instead of leaking the
     * activity and firing on a detached button.
     */
    private fun showDeleteConfirmDialog(activity: Activity, selected: List<Archive>) {
        val tanks = callback.isTankMode()
        val messageRes = if (tanks) R.plurals.batch_tank_delete_confirm_message else R.plurals.batch_delete_confirm_message
        val op = if (tanks) BatchOp.DeleteTanks else BatchOp.DeleteArchives
        val dialog = AlertDialog.Builder(activity)
            .setTitle(if (tanks) R.string.tank_delete else R.string.lrr_delete_confirm_title)
            .setMessage(activity.resources.getQuantityString(messageRes, selected.size, selected.size))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.lrr_delete_confirm_button, null)
            .create()

        var countdownTimer: CountDownTimer? = null

        dialog.setOnShowListener {
            val positiveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positiveButton.setTextColor(
                activity.attrColor(R.attr.destructiveColor)
            )

            if (PrivacySettings.getDeleteConfirmCountdown()) {
                positiveButton.isEnabled = false
                countdownTimer = object : CountDownTimer(COUNTDOWN_MILLIS, COUNTDOWN_INTERVAL) {
                    override fun onTick(millisUntilFinished: Long) {
                        positiveButton.text = activity.getString(
                            R.string.lrr_delete_countdown,
                            (millisUntilFinished / COUNTDOWN_INTERVAL).toInt() + 1
                        )
                    }

                    override fun onFinish() {
                        positiveButton.setText(R.string.lrr_delete_confirm_button)
                        positiveButton.isEnabled = true
                    }
                }.also { it.start() }
            } else {
                positiveButton.isEnabled = true
                positiveButton.setText(R.string.lrr_delete_confirm_button)
            }

            positiveButton.setOnClickListener {
                countdownTimer?.cancel()
                dialog.dismiss()
                callback.viewModel.runBatch(op, selected)
                callback.exitSelection()
            }
        }

        dialog.setOnDismissListener {
            countdownTimer?.cancel()
            countdownTimer = null
        }

        dialog.show()
    }

    // ─── Internals ───────────────────────────────────────────────────────

    private fun isRunning(): Boolean = callback.viewModel.batchProgress.value != null

    /** Common op-entry guard: no-op while a run is in flight or on empty selection. */
    private fun takeSelection(): List<Archive>? {
        if (isRunning()) return null
        return callback.selectedArchives().takeIf { it.isNotEmpty() }
    }

    private fun setOpButtonsEnabled(enabled: Boolean) {
        val alpha = if (enabled) 1f else DISABLED_ALPHA
        listOf(downloadButton, categoryButton, tankoubonButton, clearNewButton, deleteButton, tankSortButton)
            .forEach {
                it.isEnabled = enabled
                it.alpha = alpha
            }
    }

    private companion object {
        const val COUNTDOWN_MILLIS = 3000L
        const val COUNTDOWN_INTERVAL = 1000L
        const val DISABLED_ALPHA = 0.35f
    }
}
