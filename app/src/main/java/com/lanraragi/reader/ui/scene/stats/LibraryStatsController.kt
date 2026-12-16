package com.lanraragi.reader.ui.scene.stats

import android.view.LayoutInflater
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.children
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import com.lanraragi.framework.drawable.RoundSideRectDrawable
import com.lanraragi.framework.scene.Announcer
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R
import com.lanraragi.reader.archive.ListUrlBuilder
import com.lanraragi.reader.ui.collectFlow
import com.lanraragi.reader.ui.scene.BaseScene
import com.lanraragi.reader.ui.scene.ServerListScene
import com.lanraragi.reader.ui.scene.gallery.list.GalleryListScene
import com.lanraragi.reader.widget.StateListLayout

/** The library side of the statistics page: the category chips, the filter box and the list. */
internal class LibraryStatsController(
    private val scene: BaseScene,
    private val root: View,
    private val viewModel: LibraryStatsViewModel,
    actions: TagActions,
) {
    private val controls: View = root.findViewById(R.id.stats_library_controls)
    private val chipScroll: HorizontalScrollView = root.findViewById(R.id.stats_category_scroll)
    private val chips: LinearLayout = root.findViewById(R.id.stats_categories)
    private val filter: EditText = root.findViewById(R.id.stats_filter)
    private val filterClear: View = root.findViewById(R.id.stats_filter_clear)
    private val states: StateListLayout = root.findViewById(R.id.state_list)
    private val refresh: SwipeRefreshLayout = root.findViewById(R.id.stats_refresh)
    private val list: RecyclerView = root.findViewById(R.id.stats_rows)
    private val layoutManager = LinearLayoutManager(root.context)

    private val adapter = LibraryRowAdapter(
        actions,
        onCategoryClick = viewModel::select,
        onUntaggedClick = {
            scene.hideSoftInput()
            GalleryListScene.startScene(scene, ListUrlBuilder().apply { mode = ListUrlBuilder.MODE_UNTAGGED })
        },
    )

    /** The category and filter the list shows; another pair starts at the top. */
    private var shown: Pair<String?, String>? = null

    init {
        list.layoutManager = layoutManager
        list.adapter = adapter
        list.itemAnimator = null
        // The rows arrive after the view state is restored.
        adapter.stateRestorationPolicy = RecyclerView.Adapter.StateRestorationPolicy.PREVENT_WHEN_EMPTY
        states.onRetry = viewModel::refresh
        refresh.setColorSchemeColors(root.context.attrColor(R.attr.widgetColorThemeAccent))
        refresh.setOnRefreshListener(viewModel::refresh)
        root.findViewById<View>(R.id.stats_gap_refresh).setOnClickListener { viewModel.refresh() }
        root.findViewById<View>(R.id.stats_gap_server).setOnClickListener {
            scene.startScene(Announcer(ServerListScene::class.java))
        }
        filter.setText(viewModel.filter)
        filter.doAfterTextChanged { viewModel.filterBy(it?.toString().orEmpty()) }
        filterClear.setOnClickListener { filter.setText("") }

        collectFlow(scene.viewLifecycleOwner, viewModel.state, ::render)
        collectFlow(scene.viewLifecycleOwner, viewModel.errors) { scene.showTip(it, BaseScene.LENGTH_LONG) }
    }

    /** The page comes on screen: see [LibraryStatsViewModel.onShown]. */
    fun onShown() = viewModel.onShown(tagTranslator(root.context))

    private fun render(state: LibraryState) {
        states.render(state.page)
        val page = state.page.items.firstOrNull()
        controls.isVisible = page != null
        refresh.isRefreshing = state.refreshing
        state.gap?.let(::renderGap)
        if (page != null) renderPage(page)
        scene.invalidateBack()
    }

    private fun renderGap(gap: LibraryGap) {
        root.findViewById<TextView>(R.id.stats_gap_title).setText(
            when (gap) {
                LibraryGap.NO_SERVER -> R.string.lrr_no_servers
                LibraryGap.NO_ARCHIVES -> R.string.stats_no_archives
                LibraryGap.NO_TAGS -> R.string.stats_no_tags
            }
        )
        root.findViewById<View>(R.id.stats_gap_message).isVisible = gap == LibraryGap.NO_TAGS
        root.findViewById<View>(R.id.stats_gap_refresh).isVisible = gap != LibraryGap.NO_SERVER
    }

    private fun renderPage(page: LibraryPage) {
        // A step back or another server changes the filter without the box.
        if (filter.text.toString() != viewModel.filter) {
            filter.setText(viewModel.filter)
            filter.setSelection(filter.length())
        }
        filterClear.isVisible = filter.length() > 0
        renderChips(page)

        val target = page.selected to page.filter
        val previous = shown
        shown = target
        if (previous == null || previous == target) {
            adapter.submitList(page.rows)
            return
        }
        if (previous == OVERVIEW) viewModel.overviewScroll = layoutManager.onSaveInstanceState()
        // Another list: nothing to diff, and a diff of two long rankings takes a while.
        adapter.submitList(null)
        adapter.submitList(page.rows)
        val back = viewModel.overviewScroll.takeIf { target == OVERVIEW }
        if (back != null) layoutManager.onRestoreInstanceState(back) else list.scrollToPosition(0)
    }

    private fun renderChips(page: LibraryPage) {
        val names = listOf<String?>(null) + page.categories
        val rebuild = chips.children.map { it.tag }.toList() != names
        if (!rebuild && shown?.first == page.selected) return
        if (rebuild) {
            chips.removeAllViews()
            for (name in names) chips.addView(newChip(name))
        }
        for (chip in chips.children) {
            val selected = chip.tag == page.selected
            val context = chip.context
            chip.isSelected = selected
            chip.background = RoundSideRectDrawable(
                context.attrColor(if (selected) R.attr.textColorThemePrimary else R.attr.tagBackgroundColor)
            )
            (chip as TextView).setTextColor(
                context.attrColor(if (selected) R.attr.contentColorThemeAccent else R.attr.tagTextColor)
            )
            if (selected) chipScroll.post { reveal(chip) }
        }
    }

    /** The chip of category [name], or of the Overview. */
    private fun newChip(name: String?): View {
        val inflater = LayoutInflater.from(chips.context)
        val chip = inflater.inflate(R.layout.item_stats_category, chips, false) as TextView
        chip.tag = name
        chip.text = if (name == null) {
            chip.context.getString(R.string.stats_overview)
        } else {
            categoryName(chip.context, name)
        }
        chip.setOnClickListener { viewModel.select(name) }
        return chip
    }

    private fun reveal(chip: View) {
        val start = chip.left - chips.paddingStart
        val end = chip.right + chips.paddingEnd - chipScroll.width
        if (start < chipScroll.scrollX) {
            chipScroll.smoothScrollTo(start, 0)
        } else if (end > chipScroll.scrollX) {
            chipScroll.smoothScrollTo(end, 0)
        }
    }

    private companion object {
        val OVERVIEW: Pair<String?, String> = null to ""
    }
}
