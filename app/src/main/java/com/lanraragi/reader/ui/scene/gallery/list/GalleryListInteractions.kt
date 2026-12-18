package com.lanraragi.reader.ui.scene.gallery.list

import android.view.View
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.server.TankoubonSupportGate
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.archive.ListUrlBuilder
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.reading.ReadingContext
import com.lanraragi.reader.reading.ReadingContextStore
import com.lanraragi.reader.settings.AppearanceSettings

/**
 * What a tap, long press or back press does on the gallery list: open or
 * toggle a row, publish the reading context for "continue to the next
 * archive", and unwind multi-select, the FAB menu, the tag filter and the
 * search before leaving.
 */
class GalleryListInteractions(private val scene: GalleryListScene) {


    fun onItemClick(view: View, position: Int): Boolean {
        val archive = scene.mHelper?.getDataAtEx(position)
        // In multi-select mode a click toggles the row instead of navigating
        // (mirrors downloads).
        // Tank pseudo-entries are NOT selectable outside tank mode (batch ops don't apply).
        scene.multiSelectHelper?.let {
            if (it.isActive) {
                if (archive != null && !GalleryListSelection.isSelectable(scene, archive)) return true
                return it.toggleChecked(position)
            }
        }
        // No reading context for tank rows: they never anchor an OnlineSearch
        // continuation (reading a member publishes ReadingContext.Tankoubon).
        if (archive != null && !isTankoubonId(archive.arcid)) {
            publishReadingContext(archive, position)
        }
        // The row lights up briefly when the user comes back to the list.
        archive?.let { scene.rowHighlighter.mark(it.arcid) }
        // Tank rows route to TankDetailScene inside the helper funnel.
        return scene.itemActionHelper?.onItemClick(view, archive) ?: false
    }

    /**
     * Capture the browse/search context so the reader can offer "continue to the
     * next archive in this list". Best-effort: must never break navigation.
     */
    private fun publishReadingContext(archive: Archive, position: Int) {
        val baseUrl = ServerConnections.active()?.baseUrl.orEmpty()
        val params = scene.shownSearch.forReadingContext()
        ReadingContextStore.publish(
            ReadingContext.OnlineSearch(
                sourceProfileId = ServerSession.getActiveProfileId(),
                sourceBaseUrl = baseUrl,
                filter = params.filter,
                category = params.category,
                sortby = params.sortby,
                order = params.order,
                newonly = params.newonly,
                untaggedonly = params.untaggedonly,
                anchorArcid = archive.arcid,
                anchorIndex = position,
                // The fold and hide-completed settings ArchiveSearchSource reads
                // when it loads this list (read again here, at the tap), so
                // resolver windows reproduce the rows the user saw.
                groupbyTanks = AppearanceSettings.getGroupTanks() &&
                    !TankoubonSupportGate.isUnsupported(baseUrl),
                hideCompleted = AppearanceSettings.getHideCompleted(),
                precedingArcid = scene.mHelper?.getDataAtEx(position - 1)?.arcid,
            )
        )
    }

    /**
     * Long-press picks the row and drags on, in or out of multi-select —
     * except on rows that cannot be selected (tank rows outside tank mode).
     */
    fun onItemLongClick(position: Int): Boolean {
        val archive = scene.mHelper?.getDataAtEx(position)
        if (archive != null && !GalleryListSelection.isSelectable(scene, archive)) return true // swallow
        return scene.multiSelectHelper?.enterAndCheck(position) ?: false
    }

    fun onBackPressed() {
        scene.tagChipHelper?.dismissPopup()
        val multiSelect = scene.multiSelectHelper
        if (multiSelect != null && multiSelect.isActive) {
            multiSelect.exit()
            return
        }

        if (scene.isFabLayoutCreated && scene.fabLayout.isExpanded) {
            scene.fabLayout.isExpanded = false
            return
        }

        val filterHelper = scene.filterHelper
        val urlBuilder = scene.mUrlBuilder
        if (filterHelper != null && urlBuilder != null && removeLastOpenFilterTag(filterHelper)) {
            urlBuilder.set(filterHelper.searchText(), ListUrlBuilder.MODE_FILTER)
            filterHelper.updateFilterIcon()

            urlBuilder.pageIndex = 0
            scene.onUpdateUrlBuilder()
            scene.mHelper?.refresh()
            scene.viewModel.setSearchChrome(SearchChrome.Normal)
            return
        }

        val handle = scene.listSearchHelper?.handleSearchBackPress() ?: false
        if (!handle) {
            scene.finish()
        }
    }

    /**
     * Whether [onBackPressed] would stay in the scene. On the home scene a back
     * that would leave goes to the system instead (back-to-home preview).
     */
    fun hasInSceneBack(): Boolean {
        if (scene.multiSelectHelper?.isActive == true) return true
        if (scene.isFabLayoutCreated && scene.fabLayout.isExpanded) return true
        val filterHelper = scene.filterHelper
        if (filterHelper != null && filterHelper.filterOpen && filterHelper.filterTagList.size > 1) return true
        return scene.listSearchHelper?.isSearchBackPending() == true
    }

    /** Drops the last tag of an open tag filter; false when the filter is closed or empty. */
    private fun removeLastOpenFilterTag(filterHelper: GalleryFilterHelper): Boolean =
        filterHelper.removeLastFilterTag()
}
