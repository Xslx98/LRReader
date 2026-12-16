package com.lanraragi.reader.ui.scene.gallery.list

import android.content.Context
import android.view.View
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.lanraragi.framework.util.attrColor
import com.lanraragi.framework.drawable.AddDeleteDrawable
import com.lanraragi.framework.drawable.DrawerArrowDrawable
import com.lanraragi.framework.widget.SearchBarMover
import com.lanraragi.reader.widget.SearchBar
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.server.ServerSession

/**
 * The controls around the gallery list: the search bar (drawables, helpers,
 * suggestions, history), the search layout, the FAB menu and the search
 * bar's scroll-away mover.
 */
object GalleryListChrome {

    /** Wires the controls of the view just created in onCreateView2. */
    fun bind(
        scene: GalleryListScene,
        context: Context,
        mainLayout: View,
        paddingTopSB: Int,
        paddingBottomFab: Int,
    ) {
        val searchBar = scene.searchBar
        val searchLayout = scene.searchLayout
        val fabLayout = scene.fabLayout
        val searchBarHelper = scene.searchBarHelper

        scene.leftDrawable = DrawerArrowDrawable(context, context.attrColor(R.attr.drawableColorPrimary))
        scene.rightDrawable = AddDeleteDrawable(context, context.attrColor(R.attr.drawableColorPrimary))
        searchBar.setLeftDrawable(scene.leftDrawable)
        val normalIcon = normalRightIcon(scene.isTankMode)
        scene.normalRightDrawable = ContextCompat.getDrawable(context, normalIcon.drawable)?.mutate()?.also {
            it.setTint(context.attrColor(R.attr.drawableColorPrimary))
        }
        scene.normalRightDescription = normalIcon.description
        searchBar.setRightDrawable(scene.normalRightDrawable ?: scene.rightDrawable)
        searchBar.setRightIconContentDescription(normalIcon.description)
        searchBar.setHelper(searchBarHelper)
        searchBar.setOnStateChangeListener(searchBarHelper)
        if (scene.isTankMode) {
            bindTankModeSearchBar(scene)
        } else {
            GallerySearchHelper.setSearchBarHint(context, searchBar)
            val historyStore = ProfileSearchHistoryStore(
                scene.viewLifecycleOwner.lifecycleScope,
                ServiceRegistry.dataModule.searchHistoryRepository,
            )
            historyStore.onRefreshed = {
                // Only an open list shows history; resume refreshes run often.
                if (searchBar.getState() == SearchBar.STATE_SEARCH_LIST) searchBar.refreshSuggestions()
            }
            scene.mHistoryStore = historyStore
            searchBar.setHistoryStore(historyStore)
            historyStore.refresh()
        }

        searchLayout.setHelper(searchBarHelper)
        searchLayout.setPadding(
            searchLayout.paddingLeft, searchLayout.paddingTop + paddingTopSB,
            searchLayout.paddingRight, searchLayout.paddingBottom + paddingBottomFab
        )

        fabLayout.autoCancel = true
        fabLayout.isExpanded = false
        fabLayout.hidePrimaryFab = false
        fabLayout.onClickFabListener = scene.mFabHelper
        fabLayout.onExpandListener = scene.mFabHelper
        scene.addAboveSnackView(fabLayout)

        scene.actionFabDrawable = AddDeleteDrawable(
            context, context.resources.getColor(R.color.primary_drawable_dark, null)
        )
        fabLayout.primaryFab.setImageDrawable(scene.actionFabDrawable)

        scene.searchFab.setOnClickListener(scene)

        if (scene.isTankMode) {
            // Create-only: no filter / refresh / random / upload menu to expand.
            for (i in fabLayout.childCount - 1 downTo 0) {
                val child = fabLayout.getChildAt(i)
                if (child !== fabLayout.primaryFab) fabLayout.removeView(child)
            }
            fabLayout.primaryFab.contentDescription = context.getString(R.string.tank_create)
        } else if (ServerSession.getServerUrl() == null) {
            val fabUpload: FloatingActionButton? = mainLayout.findViewById(R.id.fab_upload)
            val fabUrlDownload: FloatingActionButton? = mainLayout.findViewById(R.id.fab_url_download)
            if (fabUpload != null) fabLayout.removeView(fabUpload)
            if (fabUrlDownload != null) fabLayout.removeView(fabUrlDownload)
        }

        scene.searchBarMover = SearchBarMover(
            checkNotNull(searchBarHelper), searchBar, scene.recyclerView, searchLayout
        )
    }

    /** The search bar's right icon in the normal state, as resources. */
    data class RightIcon(@DrawableRes val drawable: Int, @StringRes val description: Int)

    /**
     * Search, which opens the search panel (it was a "+" that read as "add"
     * next to the quick-search drawer's own "+"), or sort in tank mode.
     */
    fun normalRightIcon(tankMode: Boolean): RightIcon =
        if (tankMode) {
            RightIcon(R.drawable.ic_sort_filter, R.string.tank_sort)
        } else {
            RightIcon(R.drawable.v_magnify_x24, R.string.search)
        }

    /**
     * Tank mode searches the loaded tanks locally: its own hint, no search
     * history, and a picked tag suggestion stays a plain tag; the right icon sorts.
     */
    private fun bindTankModeSearchBar(scene: GalleryListScene) {
        scene.searchBar.searchesLocally = true
        scene.searchBar.setEditTextHint(R.string.tank_picker_search_hint)
    }
}
