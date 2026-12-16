package com.lanraragi.reader.ui.scene.stats

import android.text.TextUtils
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R
import com.lanraragi.reader.stats.ReadingStatsCalculator
import com.lanraragi.reader.ui.list.ListScreenState
import com.lanraragi.reader.widget.StateListLayout
import java.util.Locale

/**
 * The reading side of the statistics page (issue #18): number tiles, the
 * per-server breakdown, the recently completed list and the tags the active
 * server's history prefers. Text only, no charts by design.
 */
internal class ReadingStatsBinder(private val root: View, onRetry: () -> Unit, private val actions: TagActions) {

    private val context = root.context
    private val states: StateListLayout = root.findViewById(R.id.state_list)
    private val perServer: LinearLayout = root.findViewById(R.id.per_server_container)
    private val recent: LinearLayout = root.findViewById(R.id.recent_container)
    private val preferences: LinearLayout = root.findViewById(R.id.tag_preference_container)

    init {
        states.onRetry = onRetry
    }

    fun render(state: ListScreenState<ReadingStatsCalculator.ReadingStats>) {
        state.items.firstOrNull()?.let(::bind)
        states.render(state)
    }

    private fun bind(stats: ReadingStatsCalculator.ReadingStats) {
        setNumber(R.id.stat_total_value, stats.totalArchives)
        setNumber(R.id.stat_completed_value, stats.completedCount)
        setNumber(R.id.stat_pages_value, stats.totalPagesRead)

        perServer.removeAllViews()
        for (server in stats.perServer) {
            perServer.addView(
                twoLineRow(
                    primary = server.serverName
                        ?: context.getString(R.string.stats_deleted_server, server.profileId),
                    secondary = context.getString(
                        R.string.stats_server_line,
                        server.archives, server.completed, server.pagesRead
                    ),
                )
            )
        }

        recent.removeAllViews()
        val visible = stats.recentlyCompleted.isNotEmpty()
        root.findViewById<View>(R.id.section_recent).isVisible = visible
        recent.isVisible = visible
        for (entry in stats.recentlyCompleted) recent.addView(singleLineRow(entry.title))
    }

    private fun setNumber(id: Int, value: Number) {
        root.findViewById<TextView>(id).text = String.format(Locale.getDefault(), "%d", value)
    }

    /** The preferred tags by category, in the library page's look; none without an active server. */
    fun bindPreference(preference: TagPreference?) {
        val title = root.findViewById<TextView>(R.id.section_tag_preference)
        title.isVisible = preference != null
        preferences.removeAllViews()
        if (preference == null) return
        title.text = context.getString(R.string.stats_tag_preference_on, preference.serverName)
        if (preference.categories.isEmpty()) {
            preferences.addView(textRow(context.getString(R.string.stats_tag_preference_none)))
            return
        }
        val translate = tagTranslator(context)
        val inflater = LayoutInflater.from(context)
        for (category in preference.categories) {
            val section = inflater.inflate(R.layout.item_stats_section, preferences, false)
            // The page insets its content already, and has no list per category to open.
            section.setPadding(-dp(CHIP_MARGIN_DP), 0, 0, section.paddingBottom)
            section.findViewById<View>(R.id.stats_section_header).apply {
                background = null
                minimumHeight = dp(32)
            }
            section.findViewById<TextView>(R.id.stats_section_name).apply {
                text = categoryName(context, category.namespace)
                // Below the section's own title.
                setTextColor(context.attrColor(android.R.attr.textColorSecondary))
            }
            val tags = category.tags.take(LibraryRows.OVERVIEW_TAGS)
                .map { LabelledTag(it, translate?.invoke(it.namespace, it.value) ?: it.value) }
            bindTagChips(section.findViewById(R.id.stats_section_tags), tags, actions)
            preferences.addView(section)
        }
    }

    private fun twoLineRow(primary: String, secondary: String): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        val pad = dp(8)
        setPadding(0, pad, 0, pad)
        addView(TextView(context).apply {
            text = primary
            setTextColor(context.attrColor(android.R.attr.textColorPrimary))
        })
        addView(TextView(context).apply {
            text = secondary
            textSize = 12f
            setTextColor(context.attrColor(android.R.attr.textColorSecondary))
        })
    }

    private fun singleLineRow(text: String): View = textRow(text).apply {
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
    }

    private fun textRow(text: String): TextView = TextView(context).apply {
        this.text = text
        val pad = dp(6)
        setPadding(0, pad, 0, pad)
        setTextColor(context.attrColor(android.R.attr.textColorSecondary))
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        /** The margin around a tag chip, taken back so that chips line up with the page's text. */
        const val CHIP_MARGIN_DP = 4
    }
}
