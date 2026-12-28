/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.lanraragi.reader.ui.scene.gallery.list

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.res.Resources
import android.graphics.Color
import android.graphics.drawable.Drawable
import androidx.core.graphics.drawable.toDrawable
import androidx.core.content.ContextCompat
import android.os.Bundle
import android.text.TextUtils
import androidx.activity.result.contract.ActivityResultContracts
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import com.lanraragi.reader.client.api.LRRHttpException
import com.lanraragi.reader.client.api.friendlyError
import com.lanraragi.reader.tankoubon.TankBrowse
import com.lanraragi.reader.ui.scene.TankDialogs
import com.lanraragi.reader.widget.drawer.DrawerLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.lanraragi.framework.util.isLightTheme
import com.lanraragi.framework.drawable.AddDeleteDrawable
import com.lanraragi.framework.drawable.DrawerArrowDrawable
import com.lanraragi.reader.widget.list.EasyRecyclerView
import com.lanraragi.reader.widget.list.HandlerDrawable
import com.lanraragi.reader.widget.list.FastScroller
import com.lanraragi.reader.R
import com.lanraragi.reader.archive.LRRUtils
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.archive.ListUrlBuilder
import com.lanraragi.reader.dao.QuickSearch
import com.lanraragi.reader.download.DownloadManager
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.ui.scene.BaseScene
import com.lanraragi.reader.ui.scene.ListMultiSelectHelper
import com.lanraragi.reader.widget.SearchBar
import com.lanraragi.reader.widget.SearchLayout
import com.lanraragi.reader.widget.SkeletonView
import com.lanraragi.framework.util.AssertUtils
import com.lanraragi.framework.util.ViewUtils
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.widget.ListRefreshLayout
import com.lanraragi.reader.widget.Ripples
import com.lanraragi.framework.scene.Announcer
import com.lanraragi.reader.ui.collectFlow
import com.lanraragi.reader.widget.ViewTransition
import com.lanraragi.reader.widget.StateListLayout
import com.lanraragi.framework.widget.FabLayout
import com.lanraragi.framework.widget.SearchBarMover
import com.lanraragi.reader.server.ServerSession

open class GalleryListScene : BaseScene(),
    EasyRecyclerView.OnItemClickListener, EasyRecyclerView.OnItemLongClickListener,
    View.OnClickListener {

    /*---------------
     Whole life cycle
     ---------------*/
    @JvmField
    var mUrlBuilder: ListUrlBuilder? = null

    /*---------------
     View life cycle — internal visibility for GalleryListHelperFactory
     ---------------*/
    internal lateinit var recyclerView: EasyRecyclerView
    internal lateinit var searchLayout: SearchLayout
    internal lateinit var searchBar: SearchBar
    internal lateinit var searchFab: View
    internal lateinit var fabLayout: FabLayout

    /** True once onCreateView2 has created the FAB menu. */
    internal val isFabLayoutCreated: Boolean
        get() = ::fabLayout.isInitialized
    internal var floatingActionButton: FloatingActionButton? = null
    internal var viewTransition: ViewTransition? = null
    private var mAdapterImpl: GalleryListAdapter? = null

    /** Exposes the adapter as its base type so GalleryListHelperFactory can call notify methods. */
    internal val adapter: GalleryAdapterNew? get() = mAdapterImpl
    @JvmField
    var mHelper: GalleryListDataHelper? = null
    internal var leftDrawable: DrawerArrowDrawable? = null
    internal var rightDrawable: AddDeleteDrawable? = null
    internal var searchBarMover: SearchBarMover? = null
    internal var actionFabDrawable: AddDeleteDrawable? = null

    /**
     * The search bar's right icon in the normal state: search (opens the
     * search panel), or sort in tank mode. [rightDrawable] (clear) takes its
     * place while searching.
     */
    internal var normalRightDrawable: Drawable? = null
    internal var normalRightDescription: Int = R.string.search

    private var mHideActionFabSlop = 0

    /** The query this scene's rows came from (C01); saved with the scene's state. */
    internal val shownSearch = ShownSearchState()
    private var mLastServerConfigVersion = ServerSession.serverConfigVersion
    private var mNavCheckedId = 0

    internal lateinit var downloadManager: DownloadManager
        private set

    internal lateinit var viewModel: GalleryListViewModel
        private set

    /*---------------
     Extracted helpers — internal visibility for GalleryListHelperFactory
     ---------------*/
    internal var filterHelper: GalleryFilterHelper? = null
    internal var stateHelper: GalleryStateHelper? = null
    internal var tagChipHelper: GalleryTagChipHelper? = null
    internal var itemActionHelper: GalleryItemActionHelper? = null
    internal var multiSelectHelper: ListMultiSelectHelper? = null
    internal var batchOpsHelper: GalleryBatchOpsHelper? = null

    /** Scene root FrameLayout: hosts the merge animation's overlay flyers. */
    private var directionCard: DirectionCard? = null
    internal var rootLayout: ViewGroup? = null

    /** True once onCreateView2 has created the list view. */
    internal val isListViewCreated: Boolean
        get() = ::recyclerView.isInitialized

    internal val tankMerge = GalleryTankMergeHelper(this)
    internal val rowHighlighter = GalleryRowHighlighter(this)
    private var loadingSkeleton: SkeletonView? = null
    private val events = GalleryListEvents(this)
    private val interactions = GalleryListInteractions(this)
    internal var uploadHelper: GalleryUploadHelper? = null
    internal var mHistoryStore: ProfileSearchHistoryStore? = null
    internal var listSearchHelper: GalleryListSearchHelper? = null
    private var mDrawerHelper: GalleryDrawerHelper? = null
    internal var mFabHelper: GalleryFabHelper? = null
    internal var searchBarHelper: GallerySearchBarHelper? = null

    private val uploadProgress = GalleryUploadProgressPresenter(this)

    /**
     * Archive-picker launcher used by [GalleryUploadHelper.showUploadFilePicker].
     * Registered as a property so registration completes before the Fragment
     * reaches STARTED — required by the AndroidX activity-result API.
     */
    private val uploadArchiveLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        // Handled directly, not through a stashed lambda: after the Activity
        // is recreated while the picker is open (rotation, process death)
        // the result reaches this new Fragment, and a stashed callback
        // would be gone — the pick silently dropped.
        val uri = if (result.resultCode == Activity.RESULT_OK) result.data?.data else null
        if (uri != null) uploadHelper?.handleUploadResult(uri)
    }

    /** Bridge for [GalleryUploadHelper.Callback.pickArchive]. */
    internal fun launchPickArchive(intent: Intent) {
        uploadArchiveLauncher.launch(intent)
    }

    private val mOnScrollListener: RecyclerView.OnScrollListener = object : RecyclerView.OnScrollListener() {
        override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {}

        override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
            if (dy >= mHideActionFabSlop) {
                stateHelper?.hideActionFab()
            } else if (dy <= -mHideActionFabSlop / 2) {
                stateHelper?.showActionFab()
            }
        }
    }

    /**
     * The list shows tankoubons only ([GalleryTankListScene], the drawer's
     * Tankoubons entry; docs/plan-2.4.0-tank-ux.md PR-B): the whole tank list
     * filtered and sorted locally, no quick-search drawer, a create-only FAB.
     */
    internal open val isTankMode: Boolean get() = false

    override fun getNavCheckedItem(): Int {
        return mNavCheckedId
    }

    @SuppressLint("RtlHardcoded")
    override fun setDrawerLockMode(lockMode: Int, edgeGravity: Int) {
        // Tank mode has no quick-search drawer: keep the right edge shut whatever
        // the search state machine asks for.
        val mode = if (isTankMode && edgeGravity == Gravity.RIGHT) DrawerLayout.LOCK_MODE_LOCKED_CLOSED else lockMode
        super.setDrawerLockMode(mode, edgeGravity)
    }

    /** Tank mode's sort choice (search bar right icon). */
    internal fun showTankSortMenu(anchor: View) {
        val current = TankBrowse.Sort.saved()
        val popup = PopupMenu(anchor.context, anchor, Gravity.END)
        for ((i, sort) in TankBrowse.Sort.entries.withIndex()) {
            popup.menu.add(0, i, i, tankSortLabel(sort)).apply {
                isCheckable = true
                isChecked = sort == current
            }
        }
        popup.menu.setGroupCheckable(0, true, true)
        popup.setOnMenuItemClickListener { item ->
            val picked = TankBrowse.Sort.entries[item.itemId]
            if (picked != current) {
                TankBrowse.Sort.save(picked)
                mHelper?.refresh()
            }
            true
        }
        popup.show()
    }

    private fun tankSortLabel(sort: TankBrowse.Sort): Int = when (sort) {
        TankBrowse.Sort.NAME -> R.string.tank_sort_name
        TankBrowse.Sort.MEMBERS -> R.string.tank_sort_members
        TankBrowse.Sort.RECENT_READ -> R.string.tank_sort_recent_read
    }

    /** Warms the tag cache, then refreshes [searchBar]'s suggestions; the fetch ends with the view. */
    internal fun warmTagSuggestions(searchBar: SearchBar) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.warmTagSuggestions()
            searchBar.refreshSuggestions()
        }
    }

    /** Tank mode's FAB: name dialog, create on the active server, reload. */
    internal fun showCreateTankDialog() {
        val context = ehContext ?: return
        TankDialogs.showNameInputDialog(context, R.string.tank_create, "") { name ->
            viewLifecycleOwner.lifecycleScope.launch {
                try {
                    if (!viewModel.createTank(name)) return@launch
                    showTip(R.string.tank_op_done, LENGTH_SHORT)
                    mHelper?.refresh()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (e: LRRHttpException) {
                    // 423: the server is busy regenerating the tank.
                    showTip(if (e.code == HTTP_LOCKED) getString(R.string.tank_locked) else friendlyError(context, e), LENGTH_SHORT)
                } catch (e: Exception) {
                    showTip(friendlyError(context, e), LENGTH_SHORT)
                }
            }
        }
    }

    private fun handleArgs(args: Bundle?) {
        val urlBuilder = mUrlBuilder
        if (args == null || urlBuilder == null) {
            return
        }

        val action = args.getString(KEY_ACTION)
        when {
            ACTION_HOMEPAGE == action -> {
                urlBuilder.reset()
            }
            ACTION_SUBSCRIPTION == action -> {
                urlBuilder.reset()
                urlBuilder.mode = ListUrlBuilder.MODE_SUBSCRIPTION
            }
            ACTION_WHATS_HOT == action -> {
                urlBuilder.reset()
                urlBuilder.mode = ListUrlBuilder.MODE_WHATS_HOT
            }
            ACTION_LIST_URL_BUILDER == action -> {
                val builder: ListUrlBuilder? = args.getParcelable(KEY_LIST_URL_BUILDER)
                if (builder != null) {
                    urlBuilder.set(builder)
                }
            }
            ACTION_TOP_LIST == action -> {
                urlBuilder.reset()
                urlBuilder.mode = ListUrlBuilder.MODE_NORMAL
            }
        }
    }

    override fun onNewArguments(args: Bundle) {
        handleArgs(args)
        onUpdateUrlBuilder()
        mHelper?.refresh()
        viewModel.setSearchChrome(SearchChrome.Normal)
        searchBarMover?.showSearchBar()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val context = ehContext
        AssertUtils.assertNotNull(context)
        // Scene-scoped: every list on the back stack (search results, tank
        // mode, the home list) has its own; it survives configuration changes.
        viewModel = ViewModelProvider(this)[GalleryListViewModel::class.java]
        downloadManager = viewModel.downloadManager

        // Start observing download changes in the ViewModel. The ViewModel owns
        // the listener and unregisters it in onCleared(). (Favourite changes are
        // deliberately NOT observed: list rows render no favourite state, so the
        // old full-range rebind on every favourite toggle updated nothing.)
        viewModel.startObservingDownloads()

        events.install()

        if (savedInstanceState == null) {
            onInit()
        } else {
            onRestore(savedInstanceState)
        }
    }

    fun onInit() {
        mUrlBuilder = ListUrlBuilder()
        handleArgs(arguments)
    }

    @Suppress("DEPRECATION")
    private fun onRestore(savedInstanceState: Bundle) {
        mUrlBuilder = savedInstanceState.getParcelable(KEY_LIST_URL_BUILDER)
        shownSearch.restore(savedInstanceState)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)

        outState.putParcelable(KEY_LIST_URL_BUILDER, mUrlBuilder)
        shownSearch.save(outState)
    }

    override fun onDestroy() {
        super.onDestroy()
        mUrlBuilder = null
        // The DownloadInfoListener is managed by the ViewModel and unregistered
        // in its onCleared() — no cleanup needed here.
    }

    fun onUpdateUrlBuilder() {
        // The query is changing (search / tag / bookmark / filter / new args):
        // the list is about to show other results, so an in-flight
        // multi-select must not survive it.
        multiSelectHelper?.exit()
        showUrlBuilder()
    }

    /** Shows the query in the search bar, the title and the drawer's checked item. */
    private fun showUrlBuilder() {
        val builder = mUrlBuilder
        val resources = resources2
        if (resources == null || builder == null || !::searchLayout.isInitialized) {
            return
        }

        renderSearchOverflow(viewModel.searchChrome.value)
        val keyword = builder.keyword
        val category = builder.category

        if (!keyword.isNullOrEmpty() && ::searchBar.isInitialized) {
            searchBar.setText(keyword)
            searchBar.cursorToEnd()
        } else if (builder.mode == ListUrlBuilder.MODE_UNTAGGED && ::searchBar.isInitialized) {
            // No words of its own: an earlier search's would be taken for it.
            searchBar.setText("")
        }

        var title = if (isTankMode) {
            keyword?.takeIf { it.isNotEmpty() } ?: resources.getString(R.string.tankoubons_title)
        } else {
            GallerySearchHelper.getSuitableTitleForUrlBuilder(resources, builder, true)
        }
        if (title == null) {
            title = resources.getString(R.string.search)
        }
        if (::searchBar.isInitialized) searchBar.setTitle(title)

        val checkedItemId = if (isTankMode) {
            R.id.nav_tankoubons
        } else if (ListUrlBuilder.MODE_NORMAL == builder.mode &&
            LRRUtils.NONE == category &&
            builder.categoryId == null &&
            TextUtils.isEmpty(keyword)
        ) {
            R.id.nav_homepage
        } else {
            0
        }
        setNavCheckedItem(checkedItemId)
        mNavCheckedId = checkedItemId
        if (checkedItemId != R.id.nav_homepage) directionCard?.refresh(false)
    }

    override fun onCreateView2(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val view = inflater.inflate(R.layout.scene_gallery_list, container, false)

        val context = ehContext!!
        AssertUtils.assertNotNull(context)
        val resources = context.resources

        mHideActionFabSlop = ViewConfiguration.get(context).scaledTouchSlop

        val mainLayout = ViewUtils.requireView(view, R.id.main_layout)
        rootLayout = mainLayout as ViewGroup
        val contentLayout = ViewUtils.requireView(mainLayout, R.id.content_layout) as StateListLayout
        recyclerView = ViewUtils.requireView(contentLayout, R.id.recycler_view) as EasyRecyclerView
        val fastScroller = ViewUtils.requireView(contentLayout, R.id.fast_scroller) as FastScroller
        val refreshLayout = ViewUtils.requireView(contentLayout, R.id.refresh_layout) as ListRefreshLayout
        bindListWidgets(context, contentLayout, refreshLayout, fastScroller)
        searchLayout = ViewUtils.requireView(mainLayout, R.id.search_layout) as SearchLayout
        searchBar = ViewUtils.requireView(mainLayout, R.id.search_bar) as SearchBar
        // Its state is a rendering of viewModel.searchChrome (saved there); its
        // own copy is not saved. The query text, in its EditText, still is.
        searchBar.isSaveEnabled = false
        fabLayout = ViewUtils.requireView(mainLayout, R.id.fab_layout) as FabLayout
        floatingActionButton = ViewUtils.requireView(fabLayout, R.id.tag_filter) as FloatingActionButton

        searchFab = ViewUtils.requireView(mainLayout, R.id.search_fab)

        val paddingTopSB = resources.getDimensionPixelOffset(R.dimen.gallery_padding_top_search_bar)
        val paddingBottomFab = resources.getDimensionPixelOffset(R.dimen.gallery_padding_bottom_fab)

        viewTransition = ViewTransition(contentLayout, searchLayout)

        // Initialize helpers
        initHelpers(context)

        // The filter is saved with the screen; show what came back.
        filterHelper?.updateFilterIcon()

        // Loads that hide the rows show a skeleton of the list instead of a spinner.
        loadingSkeleton = SkeletonView(context).also {
            it.setPadding(0, paddingTopSB, 0, 0)
            (ViewUtils.requireView(contentLayout, R.id.state_progress) as ViewGroup).addView(
                it,
                ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }
        shapeLoadingSkeleton()
        fastScroller.setOnDragHandlerListener(searchBarHelper)

        mAdapterImpl = GalleryListAdapter(
            inflater, resources,
            recyclerView, AppearanceSettings.getListMode()
        )
        recyclerView.selector = Ripples.rippleDrawable(
            !context.isLightTheme(),
            Color.TRANSPARENT.toDrawable()
        )
        recyclerView.setDrawSelectorOnTop(true)
        recyclerView.setClipToPadding(false)
        recyclerView.setOnItemClickListener(this)
        recyclerView.setOnItemLongClickListener(this)
        mAdapterImpl?.let { adapter ->
            // Rows arrive from the ViewModel: keep a restored scroll position until they are there.
            adapter.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
            mHelper?.attach(contentLayout, refreshLayout, recyclerView, adapter)
            GalleryListSelection.bind(this, adapter, mainLayout)
        }
        observeList()
        recyclerView.addOnScrollListener(mOnScrollListener)
        fastScroller.setPadding(
            fastScroller.paddingLeft, fastScroller.paddingTop + paddingTopSB,
            fastScroller.paddingRight, fastScroller.paddingBottom
        )

        refreshLayout.offsetHeader(paddingTopSB)

        GalleryListChrome.bind(this, context, mainLayout, paddingTopSB, paddingBottomFab)

        // The query is the same one (a new view of it): the selection stays.
        showUrlBuilder()

        // Restore state
        // The chrome the ViewModel holds (saved with the screen), without animation;
        // later changes animate.
        stateHelper?.render(viewModel.searchChrome.value, false)
        collectFlow(viewLifecycleOwner, viewModel.searchChrome) {
            stateHelper?.render(it, true)
            refreshDirectionCard()
            renderSearchOverflow(it)
        }

        // The ViewModel keeps the list across a rotation; only a new (or a
        // process-death restored) screen loads.
        mHelper?.firstRefresh()

        return view
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        bindCategoryEditor()
        com.lanraragi.reader.ui.scene.BatchTagDialog(this) {
            multiSelectHelper?.exit()
            mHelper?.refresh()
        }
        // Batch progress drives the bottom action bar. View-scoped (not
        // fragment-scoped like the onCreate collectors) so a re-created view
        // does not stack duplicate collectors targeting a dead helper.
        // batchProgress is a replayed StateFlow, so a fresh view re-renders the
        // current progress on re-attach. batchResultEvent (replay=0) is instead
        // collected fragment-scoped in onCreate + buffered, so a batch finishing
        // while this list is detached under a pushed scene is not lost.
        collectFlow(viewLifecycleOwner, viewModel.batchProgress) {
            batchOpsHelper?.onBatchProgress(it)
        }
        // Upload progress/result rendering is view-scoped so it never pokes
        // mHelper on a detached scene. StateFlow replay restores the dialog on
        // re-attach mid-upload and defers a Success that landed while this
        // scene was covered to return time.
        collectFlow(viewLifecycleOwner, viewModel.uploadState) { state ->
            uploadProgress.render(state)
        }
    }

    private fun initHelpers(context: Context) {
        val result = GalleryListHelperFactory.create(this, context)
        filterHelper = result.filterHelper
        stateHelper = result.stateHelper
        itemActionHelper = result.itemActionHelper
        tagChipHelper = result.tagChipHelper
        mHelper = result.dataHelper
        listSearchHelper = result.listSearchHelper
        uploadHelper = result.uploadHelper
        searchBarHelper = result.searchBarHelper
        mFabHelper = result.fabHelper
        mDrawerHelper = result.drawerHelper
    }

    /** Entry point for [GalleryUploadHelper] — hand the prepared request to the ViewModel. */
    internal fun startArchiveUpload(request: GalleryListViewModel.UploadRequest) {
        viewModel.uploadArchive(request)
    }

    override fun onPause() {
        super.onPause()
        // A merge mid-flight would be burned off-screen: settle the list now.
        cancelTankMerge()
    }

    override fun onDestroyView() {
        super.onDestroyView()

        cancelTankMerge()
        directionCard?.destroy()
        directionCard = null
        rootLayout = null
        loadingSkeleton = null
        searchBarMover?.cancelAnimation()
        searchBarMover = null
        mHelper?.detach()
        if (::recyclerView.isInitialized) {
            recyclerView.stopScroll()
        }
        if (::fabLayout.isInitialized) {
            removeAboveSnackView(fabLayout)
        }

        uploadProgress.dismiss()

        mAdapterImpl = null
        viewTransition = null
        leftDrawable = null
        rightDrawable = null
        actionFabDrawable = null
        normalRightDrawable = null
        multiSelectHelper?.detach()
        multiSelectHelper = null
        batchOpsHelper = null
        uploadHelper = null
        listSearchHelper = null
        mFabHelper = null
        searchBarHelper = null
    }

    // Delegation methods for BookmarksDraw (which references scene directly)

    fun showQuickSearchTipDialog(
        list: List<QuickSearch>,
        adapter: ArrayAdapter<QuickSearch>, listView: ListView, tip: TextView
    ) {
        mDrawerHelper?.showQuickSearchTipDialog(list, adapter, listView, tip)
    }

    fun showAddQuickSearchDialog(
        list: List<QuickSearch>,
        adapter: ArrayAdapter<QuickSearch>, listView: ListView, tip: TextView
    ) {
        mDrawerHelper?.showAddQuickSearchDialog(list, adapter, listView, tip)
    }

    // Expose drawPager for BookmarksDraw
    val drawPager get() = mDrawerHelper?.drawPager

    @SuppressLint("RtlHardcoded", "NonConstantResourceId")
    override fun onCreateDrawerView(
        inflater: LayoutInflater, container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        if (isTankMode) return null
        return mDrawerHelper?.onCreateDrawerView(inflater, container, savedInstanceState)
    }

    internal fun refreshDirectionCard() {
        val home = mNavCheckedId == R.id.nav_homepage && viewModel.searchChrome.value == SearchChrome.Normal
        directionCard?.refresh(home && multiSelectHelper?.isActive != true && isResumed)
    }

    override fun onResume() {
        super.onResume()
        refreshDirectionCard()
        // Re-sync the history snapshot: the active profile may have changed
        // while this scene was backgrounded.
        mHistoryStore?.refresh()
        tankMerge.rebindTankRowsIfCoverStampMoved()
        adapter?.let {
            it.setType(AppearanceSettings.getListMode())
            it.refreshColumnSize()
            // Back from the reader (or settings): the "p/NP" labels follow the
            // pages read since. Payload bind, so thumbnails keep loading.
            it.notifyItemRangeChanged(0, it.itemCount, GalleryAdapterNew.PAYLOAD_READ_PROGRESS)
        }
        shapeLoadingSkeleton()
        mDrawerHelper?.onResume()

        events.drainOnResume()
        rowHighlighter.flushAfterReturn()

        // Auto-refresh when active server config changed (edit/switch/add)
        val currentVersion = ServerSession.serverConfigVersion
        if (currentVersion != mLastServerConfigVersion) {
            mLastServerConfigVersion = currentVersion
            // The whole result set is replaced by another server's data — a
            // stale selection must not carry across profiles.
            multiSelectHelper?.exit()
            mHelper?.refresh()
        }
    }

    override fun onBackPressed() {
        interactions.onBackPressed()
    }

    /** The first-load skeleton takes the shape of the current list mode. */
    private fun shapeLoadingSkeleton() {
        val skeleton = loadingSkeleton ?: return
        if (AppearanceSettings.getListMode() == GalleryAdapterNew.TYPE_GRID) {
            skeleton.shape = SkeletonView.Shape.GRID
            skeleton.columnWidth = resources.getDimensionPixelOffset(AppearanceSettings.getThumbSizeResId())
        } else {
            skeleton.shape = SkeletonView.Shape.LIST
        }
    }

    override fun hasInSceneBack(): Boolean = interactions.hasInSceneBack()

    override fun onItemClick(parent: EasyRecyclerView, view: View, position: Int, id: Long): Boolean =
        interactions.onItemClick(view, position)

    override fun onItemLongClick(parent: EasyRecyclerView, view: View, position: Int, id: Long): Boolean =
        onListItemLongClick(position)

    /** Long-press picks the row and drags on (in or out of multi-select) — except on tank pseudo-entries. */
    internal fun onListItemLongClick(position: Int): Boolean = interactions.onItemLongClick(position)

    override fun onClick(v: View) {
        listSearchHelper?.onSearchFabClick()
    }

    // SearchBar, SearchLayout, SearchBarMover, FastScroller callbacks are
    // handled by GallerySearchBarHelper (registered in initHelpers)

    // Inner adapter — too small to extract

    /** Settles an in-flight merge (end state applied, feedback delivered). */
    internal fun cancelTankMerge() {
        tankMerge.cancelTankMerge()
    }

    /** The list's refresh layout, fast scroller and empty tip. */
    private fun bindListWidgets(
        context: Context,
        list: StateListLayout,
        refreshLayout: ListRefreshLayout,
        fastScroller: FastScroller,
    ) {
        fastScroller.attachToRecyclerView(recyclerView)
        fastScroller.setHandlerDrawable(HandlerDrawable().apply { setColor(context.attrColor(R.attr.widgetColorThemeAccent)) })
        refreshLayout.setColorSchemeResources(
            R.color.loading_indicator_red,
            R.color.loading_indicator_purple,
            R.color.loading_indicator_blue,
            R.color.loading_indicator_cyan,
            R.color.loading_indicator_green,
            R.color.loading_indicator_yellow,
        )
        // An empty answer: the sad pandroid; a tap loads again.
        (ViewUtils.requireView(list, R.id.state_empty) as TextView).apply {
            val drawable = ContextCompat.getDrawable(context, R.drawable.big_sad_pandroid)
            drawable?.setBounds(0, 0, drawable.intrinsicWidth, drawable.intrinsicHeight)
            setCompoundDrawables(null, drawable, null, null)
            setOnClickListener { mHelper?.refresh() }
        }
    }

    /** The list state, its failure notices and the searches that landed, while the view is up. */
    private fun observeList() {
        collectFlow(viewLifecycleOwner, viewModel.listState) { state ->
            mHelper?.render(state)
            // Checks of rows the list no longer holds go: a selection restored
            // after process death keeps only what the first load brought back
            // (none if it failed). Loads that start the list over have
            // already ended the mode (GalleryListDataHelper.load).
            if (state !is GalleryListState.Loading && state !is GalleryListState.Idle) {
                multiSelectHelper?.retainAll(state.pages.rows.map { it.arcid })
            }
        }
        collectFlow(viewLifecycleOwner, viewModel.listNotice) { mHelper?.showNotice(it) }
        collectFlow(viewLifecycleOwner, viewModel.searchLanded) { params ->
            if (params == null) return@collectFlow
            shownSearch.onLoaded(params)
            // Time-to-fully-drawn = first list page landed. Idempotent: the
            // framework reports once per activity.
            activity?.reportFullyDrawn()
            if (com.lanraragi.reader.reading.ReadingDirections.AVAILABLE) {
                val root = rootLayout as? android.widget.FrameLayout ?: return@collectFlow
                root.post {
                    if (rootLayout === root && !isTankMode) {
                        if (directionCard == null) directionCard = DirectionCard(root)
                        refreshDirectionCard()
                    }
                }
            }
        }
    }

    private inner class GalleryListAdapter(
        inflater: LayoutInflater,
        resources: Resources, recyclerView: RecyclerView, type: Int
    ) : GalleryAdapterNew(inflater, resources, recyclerView, type, true) {

        override fun getItemCount(): Int {
            return mHelper?.size() ?: 0
        }

        override fun getDataAt(position: Int): Archive? {
            return mHelper?.getDataAtEx(position)
        }
    }

    companion object {
        private const val TAG = "GalleryListScene"

        const val KEY_ACTION = "action"
        const val ACTION_HOMEPAGE = "action_homepage"
        const val ACTION_SUBSCRIPTION = "action_subscription"
        const val ACTION_WHATS_HOT = "action_whats_hot"

        /** The scene action for the launch page setting ([AppearanceSettings.getLaunchPage]). */
        fun launchPageAction(launchPage: Int): String = when (launchPage) {
            1 -> ACTION_SUBSCRIPTION
            2 -> ACTION_WHATS_HOT
            else -> ACTION_HOMEPAGE
        }
        const val ACTION_TOP_LIST = "action_top_list"
        const val ACTION_LIST_URL_BUILDER = "action_list_url_builder"

        const val KEY_LIST_URL_BUILDER = "list_url_builder"
        private const val HTTP_LOCKED = 423

        @JvmStatic
        fun startScene(scene: com.lanraragi.framework.scene.SceneFragment, lub: ListUrlBuilder) {
            scene.startScene(getStartAnnouncer(lub))
        }

        @JvmStatic
        fun getStartAnnouncer(lub: ListUrlBuilder): Announcer {
            val args = Bundle()
            args.putString(KEY_ACTION, ACTION_LIST_URL_BUILDER)
            args.putParcelable(KEY_LIST_URL_BUILDER, lub)
            return Announcer(GalleryListScene::class.java).setArgs(args)
        }
    }
}
