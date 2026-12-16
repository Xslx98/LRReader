package com.lanraragi.reader.ui.scene.stats

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.lanraragi.reader.R
import java.util.Locale

/** Draws the [LibraryRow]s. */
internal class LibraryRowAdapter(
    private val actions: TagActions,
    private val onCategoryClick: (String) -> Unit,
    private val onUntaggedClick: () -> Unit,
) : ListAdapter<LibraryRow, RecyclerView.ViewHolder>(DIFF) {

    private class Holder(view: View) : RecyclerView.ViewHolder(view)

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is LibraryRow.Rank -> R.layout.item_stats_rank
        is LibraryRow.Section -> R.layout.item_stats_section
        is LibraryRow.Summary -> R.layout.item_stats_summary
        LibraryRow.NoMatch -> R.layout.item_stats_no_match
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder =
        Holder(LayoutInflater.from(parent.context).inflate(viewType, parent, false))

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        when (val row = getItem(position)) {
            is LibraryRow.Rank -> bindRank(holder.itemView, row)
            is LibraryRow.Section -> bindSection(holder.itemView, row)
            is LibraryRow.Summary -> bindSummary(holder.itemView, row)
            LibraryRow.NoMatch -> Unit
        }
    }

    private fun bindRank(view: View, row: LibraryRow.Rank) {
        val stat = row.tag.stat
        view.findViewById<TextView>(R.id.stats_rank_name).text = row.tag.label
        view.findViewById<TextView>(R.id.stats_rank_count).text =
            String.format(Locale.getDefault(), "%d", stat.count)
        // A mixed list has no bar, its counts do not share a scale; it says the category instead.
        val detail = listOfNotNull(
            if (row.share == null) categoryName(view.context, stat.namespace) else null,
            if (row.tag.isTranslated) stat.value else null,
        )
        view.findViewById<TextView>(R.id.stats_rank_detail).apply {
            text = detail.joinToString(" · ")
            isVisible = detail.isNotEmpty()
        }
        view.findViewById<ProgressBar>(R.id.stats_rank_bar).apply {
            isVisible = row.share != null
            progress = ((row.share ?: 0f) * max).toInt()
        }
        view.setOnClickListener { actions.onTagClick(stat) }
        view.setOnLongClickListener {
            actions.onTagLongClick(stat)
            true
        }
    }

    private fun bindSection(view: View, row: LibraryRow.Section) {
        view.findViewById<TextView>(R.id.stats_section_name).text = categoryName(view.context, row.namespace)
        view.findViewById<TextView>(R.id.stats_section_more).text =
            view.context.getString(R.string.stats_section_more, row.total)
        view.findViewById<View>(R.id.stats_section_header).setOnClickListener { onCategoryClick(row.namespace) }
        bindTagChips(view.findViewById(R.id.stats_section_tags), row.tags, actions)
    }

    private fun bindSummary(view: View, row: LibraryRow.Summary) {
        val context = view.context
        val coverage = row.coverage
        val lacking = coverage != null && coverage.lacking > 0
        view.findViewById<TextView>(R.id.stats_coverage).apply {
            isVisible = coverage != null
            text = when {
                coverage == null -> null
                lacking -> context.getString(R.string.stats_coverage, coverage.total, coverage.lacking)
                else -> context.getString(R.string.stats_coverage_full, coverage.total)
            }
            setOnClickListener { onUntaggedClick() }
            isClickable = lacking
        }
        view.findViewById<View>(R.id.stats_coverage_low).isVisible = coverage?.mostlyLacking == true
        view.findViewById<View>(R.id.stats_hide_completed).isVisible = row.hideCompleted
    }

    private companion object {
        val DIFF = object : DiffUtil.ItemCallback<LibraryRow>() {
            override fun areItemsTheSame(old: LibraryRow, new: LibraryRow): Boolean = when (old) {
                is LibraryRow.Rank -> new is LibraryRow.Rank && old.tag.stat.tag == new.tag.stat.tag
                is LibraryRow.Section -> new is LibraryRow.Section && old.namespace == new.namespace
                is LibraryRow.Summary -> new is LibraryRow.Summary
                LibraryRow.NoMatch -> new == LibraryRow.NoMatch
            }

            override fun areContentsTheSame(old: LibraryRow, new: LibraryRow): Boolean = old == new
        }
    }
}
