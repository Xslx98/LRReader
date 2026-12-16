package com.lanraragi.reader.ui.scene.stats

import android.content.Context
import android.text.TextUtils
import android.view.LayoutInflater
import android.widget.TextView
import com.lanraragi.framework.drawable.RoundSideRectDrawable
import com.lanraragi.framework.util.attrColor
import com.lanraragi.framework.widget.AutoWrapLayout
import com.lanraragi.reader.R
import com.lanraragi.reader.archive.ListUrlBuilder
import com.lanraragi.reader.archive.TagQuery
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.stats.TagStat
import com.lanraragi.reader.tagtranslation.TagTranslationDatabase
import com.lanraragi.reader.ui.scene.BaseScene
import com.lanraragi.reader.ui.scene.gallery.list.GalleryListScene
import com.lanraragi.reader.ui.scene.gallery.list.GalleryListSceneDialog

/** What a tag does on the statistics page: a tap searches it, a long press opens the tag dialog. */
internal interface TagActions {
    fun onTagClick(tag: TagStat)
    fun onTagLongClick(tag: TagStat)
}

internal class SceneTagActions(private val scene: BaseScene) : TagActions {

    override fun onTagClick(tag: TagStat) {
        scene.hideSoftInput()
        val lub = ListUrlBuilder()
        lub.mode = ListUrlBuilder.MODE_TAG
        lub.keyword = TagQuery.exact(tag.tag)
        GalleryListScene.startScene(scene, lub)
    }

    override fun onTagLongClick(tag: TagStat) {
        val context = scene.context ?: return
        GalleryListSceneDialog(scene).apply {
            setTagName(tag.tag)
            showTagLongPressDialog(TagTranslationDatabase.getInstance(context))
        }
    }
}

/** Namespace and value to the text to show, or null when tags are not translated. */
internal fun tagTranslator(context: Context): ((String, String) -> String)? {
    if (!AppearanceSettings.getShowTagTranslations()) return null
    val database = TagTranslationDatabase.getInstance(context) ?: return null
    return { namespace, value -> database.translateTag(namespace, value) ?: value }
}

private val CATEGORY_NAMES = mapOf(
    "female" to R.string.stats_ns_female,
    "male" to R.string.stats_ns_male,
    "mixed" to R.string.stats_ns_mixed,
    "artist" to R.string.stats_ns_artist,
    "group" to R.string.stats_ns_group,
    "parody" to R.string.stats_ns_parody,
    "series" to R.string.stats_ns_series,
    "character" to R.string.stats_ns_character,
    "other" to R.string.stats_ns_other,
    "location" to R.string.stats_ns_location,
    "" to R.string.stats_ns_none,
    "category" to R.string.stats_ns_category,
    "language" to R.string.stats_ns_language,
    "event" to R.string.stats_ns_event,
)

/**
 * The name of a tag category. Own strings, not the translation dataset: it
 * calls `series` and `parody` the same. A namespace the user made up is its own name.
 */
internal fun categoryName(context: Context, namespace: String): String =
    CATEGORY_NAMES[namespace]?.let(context::getString) ?: namespace

/** Shows [tags] as chips with their counts in [flow]. */
internal fun bindTagChips(flow: AutoWrapLayout, tags: List<LabelledTag>, actions: TagActions) {
    flow.removeAllViews()
    val context = flow.context
    val inflater = LayoutInflater.from(context)
    val color = context.attrColor(R.attr.tagBackgroundColor)
    for (tag in tags) {
        val chip = inflater.inflate(R.layout.item_gallery_tag, flow, false) as TextView
        chip.text = context.getString(R.string.stats_tag_chip, tag.label, tag.stat.count)
        chip.maxLines = 1
        chip.ellipsize = TextUtils.TruncateAt.END
        chip.background = RoundSideRectDrawable(color)
        chip.setOnClickListener { actions.onTagClick(tag.stat) }
        chip.setOnLongClickListener {
            actions.onTagLongClick(tag.stat)
            true
        }
        flow.addView(chip)
    }
}
