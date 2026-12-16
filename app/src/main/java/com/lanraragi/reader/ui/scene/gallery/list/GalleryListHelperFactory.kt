package com.lanraragi.reader.ui.scene.gallery.list

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.view.LayoutInflater
import android.view.View
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.lanraragi.framework.drawable.AddDeleteDrawable
import com.lanraragi.framework.drawable.DrawerArrowDrawable
import com.lanraragi.reader.R
import com.lanraragi.reader.tagtranslation.TagTranslationDatabase
import com.lanraragi.reader.tankoubon.TankBrowse
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.archive.ListUrlBuilder
import com.lanraragi.reader.ui.scene.BaseScene
import com.lanraragi.reader.widget.SearchBar
import com.lanraragi.reader.widget.SearchLayout
import com.lanraragi.framework.scene.Announcer
import com.lanraragi.reader.widget.ViewTransition
import com.lanraragi.framework.widget.FabLayout
import com.lanraragi.framework.widget.SearchBarMover
import androidx.recyclerview.widget.RecyclerView

/**
 * Factory that constructs all helpers for [GalleryListScene], wiring each
 * helper's Callback to the Scene's fields. Extracted to reduce GalleryListScene
 * line count by moving verbose anonymous-Callback construction out.
 *
 * All helpers are returned via [Result] so the Scene can assign them to its
 * fields in a single destructure.
 */
internal object GalleryListHelperFactory {

    data class Result(
        val filterHelper: GalleryFilterHelper,
        val stateHelper: GalleryStateHelper,
        val itemActionHelper: GalleryItemActionHelper,
        val tagChipHelper: GalleryTagChipHelper,
        val dataHelper: GalleryListDataHelper,
        val listSearchHelper: GalleryListSearchHelper,
        val uploadHelper: GalleryUploadHelper,
        val searchBarHelper: GallerySearchBarHelper,
        val fabHelper: GalleryFabHelper,
        val drawerHelper: GalleryDrawerHelper
    )

    /**
     * Build all helpers for the given scene. Call this from
     * [GalleryListScene.onCreateView2] after view references are set.
     */
    @SuppressLint("RtlHardcoded")
    fun create(scene: GalleryListScene, context: Context): Result {
        val filterHelper = GalleryFilterHelper(scene.viewModel.tagFilter, object : GalleryFilterHelper.Callback {
            override fun getFilterFab(): FloatingActionButton? = scene.floatingActionButton
        })

        val stateHelper = GalleryStateHelper(object : GalleryStateHelper.Callback {
            override fun getSearchBar(): SearchBar? = scene.searchBar
            override fun getSearchBarMover(): SearchBarMover? = scene.searchBarMover
            override fun getViewTransition(): ViewTransition? = scene.viewTransition
            override fun getSearchLayout(): SearchLayout? = scene.searchLayout
            override fun getFabLayout(): FabLayout? = scene.fabLayout
            override fun getSearchFab(): View? = scene.searchFab
            override fun getActionFabDrawable(): AddDeleteDrawable? = scene.actionFabDrawable
            override fun getLeftDrawable(): DrawerArrowDrawable? = scene.leftDrawable
            override fun getRightDrawable(): AddDeleteDrawable? = scene.rightDrawable
            override fun setDrawerLockMode(mode: Int, gravity: Int) =
                scene.setDrawerLockMode(mode, gravity)
            override fun onRightIconNormal(normal: Boolean) {
                val normalIcon = scene.normalRightDrawable ?: return
                scene.searchBar.setRightDrawable(if (normal) normalIcon else scene.rightDrawable)
                if (normal) scene.searchBar.setRightIconContentDescription(scene.normalRightDescription)
            }
        })

        val itemActionHelper = GalleryItemActionHelper(object : GalleryItemActionHelper.Callback {
            override fun getSceneFragment() = scene
            override fun startScene(announcer: Announcer) = scene.startScene(announcer)
        })

        val tagChipHelper = GalleryTagChipHelper(object : GalleryTagChipHelper.Callback {
            override fun getHostContext(): Context? = scene.ehContext
            override fun requireContext(): Context = scene.requireContext()
            override fun getLayoutInflater(): LayoutInflater = scene.layoutInflater
            override fun isDrawersVisible(): Boolean = scene.isDrawersVisible()
            override fun closeDrawer(gravity: Int) = scene.closeDrawer(gravity)
            override fun getUrlBuilder(): ListUrlBuilder? = scene.mUrlBuilder
            override fun getContentHelper() = scene.mHelper
            override fun tagKeyword(tag: String): String = GallerySearchHelper.tagKeyword(tag, scene.isTankMode)
            override fun isFilterOpen(): Boolean = scene.filterHelper?.filterOpen ?: false
            override fun buildFilterSearch(tagName: String): String =
                scene.filterHelper?.searchTagBuild(tagName) ?: tagName
            override fun updateFilterDisplay() {
                scene.filterHelper?.updateFilterIcon()
                // The chip sits in a popup window: the stage, which re-reads
                // who takes back after each touch of its own, never saw the tap.
                scene.invalidateBack()
            }
            override fun onUpdateUrlBuilder() = scene.onUpdateUrlBuilder()
            override fun setChrome(chrome: SearchChrome) = scene.viewModel.setSearchChrome(chrome)
            override fun onItemClick(view: View?, gi: Archive?): Boolean =
                scene.itemActionHelper?.onItemClick(view, gi) ?: false
            override fun onItemLongClick(position: Int): Boolean =
                scene.onListItemLongClick(position)
            override fun getBaseScene(): BaseScene = scene
        })
        tagChipHelper.setEhTags(TagTranslationDatabase.getInstance(context))

        val dataHelper = GalleryListDataHelper(object : GalleryListDataHelper.Callback {
            override fun getHostContext(): Context? = scene.ehContext
            override fun currentQuery() = GalleryListQuery.of(
                scene.mUrlBuilder,
                scene.searchLayout.sortBy,
                scene.searchLayout.sortOrder,
                scene.isTankMode,
                if (scene.isTankMode) TankBrowse.Sort.saved() else TankBrowse.Sort.NAME,
            )
            override fun showSearchBar() { scene.searchBarMover?.showSearchBar() }
            override fun showActionFab() { scene.stateHelper?.showActionFab() }
            override fun getString(resId: Int): String = scene.getString(resId)
            override fun exitMultiSelect() { scene.multiSelectHelper?.exit() }
            override fun cancelTankMerge() { scene.cancelTankMerge() }
        }, scene.viewModel)

        val listSearchHelper = GalleryListSearchHelper(object : GalleryListSearchHelper.Callback {
            override fun getSearchBar(): SearchBar? = scene.searchBar
            override fun getSearchLayout(): SearchLayout? = scene.searchLayout
            override fun getUrlBuilder(): ListUrlBuilder? = scene.mUrlBuilder
            override fun getContentHelper(): GalleryListDataHelper? = scene.mHelper
            override fun chrome(): SearchChrome = scene.viewModel.searchChrome.value
            override fun setChrome(chrome: SearchChrome) = scene.viewModel.setSearchChrome(chrome)
            override fun getRecyclerView(): RecyclerView? = scene.recyclerView
            override fun onUpdateUrlBuilder() = scene.onUpdateUrlBuilder()
            override fun showTip(message: String, length: Int) = scene.showTip(message, length)
            override fun toggleDrawer(gravity: Int) = scene.toggleDrawer(gravity)
            override fun hideSoftInput() = scene.hideSoftInput()
            override fun onTankSortClick(): Boolean {
                if (!scene.isTankMode) return false
                scene.showTankSortMenu(scene.searchBar.findViewById(R.id.search_action) ?: scene.searchBar)
                return true
            }
        })

        val uploadHelper = GalleryUploadHelper(object : GalleryUploadHelper.Callback {
            override fun showTip(message: String, length: Int) = scene.showTip(message, length)
            override fun showTip(resId: Int, length: Int) = scene.showTip(resId, length)
            override fun refreshList() { scene.mHelper?.refresh() }
            override fun getHostActivity(): Activity? = scene.activity2
            override fun getHostContext(): Context? = scene.ehContext
            override fun getHostString(resId: Int): String = scene.getString(resId)
            override fun getHostString(resId: Int, vararg formatArgs: Any): String = scene.getString(resId, *formatArgs)
            override fun pickArchive(intent: Intent) = scene.launchPickArchive(intent)
            override fun startUpload(request: GalleryListViewModel.UploadRequest) =
                scene.startArchiveUpload(request)
        })

        val searchBarHelper = GallerySearchBarHelper(
            listSearchHelper = { scene.listSearchHelper },
            stateHelper = { scene.stateHelper },
            searchBarMover = { scene.searchBarMover },
            contentHelper = { scene.mHelper },
            setDrawerLockMode = scene::setDrawerLockMode,
            doBackPress = scene::onBackPressed,
            warmTagSuggestions = scene::warmTagSuggestions,
        )

        val fabHelper = GalleryFabHelper(
            stateHelper = { scene.stateHelper },
            contentHelper = { scene.mHelper },
            filterHelper = { scene.filterHelper },
            itemActionHelper = { scene.itemActionHelper },
            uploadHelper = { scene.uploadHelper },
            createTank = {
                if (scene.isTankMode) scene.showCreateTankDialog()
                scene.isTankMode
            },
        )

        val drawerHelper = GalleryDrawerHelper(object : GalleryDrawerHelper.Callback {
            override fun getHostContext(): Context? = scene.ehContext
            override fun getHostActivity(): Activity? = scene.activity2
            override fun getScene(): GalleryListScene = scene
            override fun getSceneTag(): String? = scene.tag
            override fun getUrlBuilder(): ListUrlBuilder? = scene.mUrlBuilder
            override fun getEhTags(): TagTranslationDatabase? = scene.tagChipHelper?.getEhTags()
            override fun showTip(resId: Int, length: Int) = scene.showTip(resId, length)
            override fun showTip(message: String, length: Int) = scene.showTip(message, length)
            override fun getString(resId: Int): String = scene.getString(resId)
            override fun getString(resId: Int, vararg formatArgs: Any): String =
                scene.getString(resId, *formatArgs)
            override fun onTagClick(tagName: String) { scene.tagChipHelper?.onTagClick(tagName) }
        })

        return Result(
            filterHelper = filterHelper,
            stateHelper = stateHelper,
            itemActionHelper = itemActionHelper,
            tagChipHelper = tagChipHelper,
            dataHelper = dataHelper,
            listSearchHelper = listSearchHelper,
            uploadHelper = uploadHelper,
            searchBarHelper = searchBarHelper,
            fabHelper = fabHelper,
            drawerHelper = drawerHelper
        )
    }
}
