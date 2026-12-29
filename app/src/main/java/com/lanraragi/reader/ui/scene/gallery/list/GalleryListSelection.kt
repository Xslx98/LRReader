package com.lanraragi.reader.ui.scene.gallery.list

import com.lanraragi.reader.ui.scene.shelf.QueuePicker
import com.lanraragi.reader.archive.BatchOp
import android.app.Activity
import android.view.View
import com.lanraragi.framework.util.ViewUtils
import com.lanraragi.reader.R
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.download.DownloadManager
import com.lanraragi.reader.ui.scene.BaseScene
import com.lanraragi.reader.ui.scene.ListMultiSelectHelper

/**
 * Multi-select on the gallery list: the thumb tap that toggles a row, the
 * batch action bar and the multi-select / drag-select helper. Tank rows are
 * never checked — except in tank mode, where they are the only rows.
 */
object GalleryListSelection {

    /** A row can be checked: tank rows in tank mode, archive rows otherwise. */
    fun isSelectable(scene: GalleryListScene, archive: Archive): Boolean =
        isTankoubonId(archive.arcid) == scene.isTankMode

    /** Wires selection for the list view just created in onCreateView2. */
    fun bind(scene: GalleryListScene, adapter: GalleryAdapterNew, mainLayout: View) {
        adapter.setThumbItemClickListener(object : GalleryAdapterNew.OnThumbItemClickListener {
            override fun onThumbItemClick(position: Int, view: View, archive: Archive?) {
                // The thumb owns its own click listener (bypasses the
                // EasyRecyclerView item-click path) — in multi-select mode it
                // must toggle the row instead of opening the tag-chip popup.
                // Tank rows stay untoggleable here too.
                if (scene.multiSelectHelper?.isActive == true &&
                    archive != null && !isSelectable(scene, archive)
                ) {
                    return
                }
                if (scene.multiSelectHelper?.toggleChecked(position) == true) return
                scene.tagChipHelper?.onThumbItemClick(position, view, archive)
            }
        })
        val recyclerView = scene.recyclerView
        val batchBar = ViewUtils.requireView(mainLayout, R.id.batch_action_bar)
        scene.batchOpsHelper = GalleryBatchOpsHelper(batchBar, object : GalleryBatchOpsHelper.Callback {
            override val activity: Activity? get() = scene.activity2
            override val viewModel: GalleryListViewModel get() = scene.viewModel
            override val downloadManager: DownloadManager
                get() = scene.downloadManager

            override fun requestNotificationPermissionForDownloads() {
                scene.requestNotificationPermissionForDownloads()
            }

            override fun selectedArchives(): List<Archive> {
                val checked = scene.multiSelectHelper?.checkedKeys.orEmpty()
                if (checked.isEmpty()) return emptyList()
                // In list order, once per arcid (a page can repeat a row
                // further back than the append de-dup looks); a row that is
                // not selectable here never reaches a batch op.
                return scene.mHelper?.data.orEmpty()
                    .filter { it.arcid in checked && isSelectable(scene, it) }
                    .distinctBy { it.arcid }
            }

            override fun addToQueue() {
                val owner = activeProfileId()
                val items = selectedArchives().map { if (it.serverProfileId == 0L) it.copy(serverProfileId = owner) else it }
                QueuePicker(scene.requireContext(), scene.viewLifecycleOwner).add(items) { exitSelection() }
            }

            override fun editTags() {
                val items = selectedArchives()
                val profile = activeProfileId()
                if (items.any { it.serverProfileId != 0L && it.serverProfileId != profile }) return
                androidx.lifecycle.ViewModelProvider(scene)[com.lanraragi.reader.ui.scene.BatchTagViewModel::class.java]
                    .start(profile, items, scene.isTankMode)
            }

            override fun activeProfileId(): Long = ServerSession.getActiveProfileId()
            override fun isSelectionActive(): Boolean = scene.multiSelectHelper?.isActive == true
            override fun exitSelection() { scene.multiSelectHelper?.exit() }
            override fun checkAllSelection() { scene.multiSelectHelper?.checkAll() }
            override fun refreshList() { scene.mHelper?.refresh() }
            override fun showTip(message: String) {
                scene.showTip(message, BaseScene.LENGTH_SHORT)
            }
            override fun showTipWithAction(message: String, actionText: String, action: () -> Unit) {
                scene.showTip(message, BaseScene.LENGTH_LONG, actionText, action)
            }
            override fun animateTankMerge(
                op: BatchOp.AddToTankoubon,
                succeeded: List<String>,
                onDone: () -> Unit,
            ) {
                scene.tankMerge.runTankMerge(op.tankId, op.tankName, op.wasEmpty, succeeded, onDone)
            }
            override fun openTankoubon(tankId: String, tankName: String) {
                scene.tankMerge.openTankoubonDetail(tankId, tankName)
            }
            override fun isTankMode(): Boolean = scene.isTankMode
        })
        val multiSelect = ListMultiSelectHelper(
            model = scene.viewModel.selection,
            recyclerView = { if (scene.isListViewCreated) scene.recyclerView else null },
            keyAt = { position -> scene.mHelper?.getDataAtEx(position)?.arcid },
            selectableKeys = {
                scene.mHelper?.data.orEmpty().filter { isSelectable(scene, it) }.map { it.arcid }
            },
            onModeChanged = { active ->
                scene.batchOpsHelper?.onModeChanged(active)
                scene.refreshDirectionCard()
                // A sideways swipe near an edge selects rows, never opens a drawer.
                scene.setDrawersLocked(active)
            },
            onCheckedChanged = { count -> scene.batchOpsHelper?.onCheckedChanged(count) },
        )
        scene.multiSelectHelper = multiSelect
        multiSelect.attach(recyclerView)
        // Unselectable rows are passed over by a drag, never checked.
        multiSelect.attachDragSelect(recyclerView, bottomOverlay = batchBar) { position ->
            scene.mHelper?.getDataAtEx(position)?.let { isSelectable(scene, it) } ?: false
        }
    }
}
