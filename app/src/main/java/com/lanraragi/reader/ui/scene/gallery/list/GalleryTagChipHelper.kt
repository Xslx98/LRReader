package com.lanraragi.reader.ui.scene.gallery.list

import com.lanraragi.reader.domain.splitNamespace
import com.lanraragi.reader.domain.tagText
import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.LinearLayout
import android.widget.PopupWindow
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.lanraragi.framework.util.attrColor
import com.lanraragi.reader.R
import com.lanraragi.reader.tagtranslation.TagTranslationDatabase
import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.archive.ListUrlBuilder
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.ui.scene.BaseScene
import com.lanraragi.reader.tagtranslation.TagTranslationUtil
import com.lanraragi.reader.widget.LoadImageViewNew

/**
 * Handles tag chip building, popup window, and tag click/long-click for GalleryListScene.
 * Extracted to reduce GalleryListScene's line count.
 */
class GalleryTagChipHelper(private val callback: Callback) {

    interface Callback {
        fun getHostContext(): Context?
        fun requireContext(): Context
        fun getLayoutInflater(): LayoutInflater
        fun isDrawersVisible(): Boolean
        fun closeDrawer(gravity: Int)
        fun getUrlBuilder(): ListUrlBuilder?
        fun getContentHelper(): GalleryListDataHelper?
        /** What a tapped tag searches here. */
        fun tagKeyword(tag: String): String
        fun isFilterOpen(): Boolean
        fun buildFilterSearch(tagName: String): String
        fun updateFilterDisplay()
        fun onUpdateUrlBuilder()
        /** Moves the search chrome to [chrome]. */
        fun setChrome(chrome: SearchChrome)
        fun onItemClick(view: View?, gi: Archive?): Boolean
        fun onItemLongClick(position: Int): Boolean
        fun getBaseScene(): BaseScene
    }

    private var popupWindow: PopupWindow? = null
    private var popupWindowPosition = -1
    private var tagDialog: GalleryListSceneDialog? = null
    private var ehTags: TagTranslationDatabase? = null

    fun setEhTags(tags: TagTranslationDatabase?) {
        ehTags = tags
    }

    fun getEhTags(): TagTranslationDatabase? = ehTags

    fun dismissPopup() {
        popupWindow?.dismiss()
        popupWindowPosition = -1
    }

    fun onThumbItemClick(position: Int, view: View, gi: Archive?) {
        val thumb: LoadImageViewNew = view.findViewById(R.id.thumb_new)
        if (thumb.isFailed) {
            thumb.load()
            return
        }

        val existingPopup = popupWindow
        if (existingPopup != null) {
            if (popupWindowPosition == position) {
                popupWindowPosition = -1
                existingPopup.dismiss()
                return
            }
            popupWindowPosition = -1
            existingPopup.dismiss()
        }

        val tgList = gi?.flatTags
        if (gi != null && (tgList == null || tgList.isEmpty())) {
            callback.onItemClick(view, gi)
            return
        }

        if (position != popupWindowPosition) {
            @SuppressLint("InflateParams")
            val popView = callback.getLayoutInflater()
                .inflate(R.layout.list_thumb_popupwindow, null) as LinearLayout
            val tagFlowLayout = buildChipGroup(gi, popView.findViewById(R.id.tab_tag_flow))

            // The cover is inset in the card: the popup spans from its right edge to the card's.
            val newPopup = PopupWindow(popView, (view.width - thumb.right).coerceAtLeast(0), thumb.height)
            popupWindow = newPopup
            newPopup.isOutsideTouchable = true
            newPopup.animationStyle = R.style.PopupWindow

            tagFlowLayout.setOnClickListener {
                popupWindowPosition = -1
                newPopup.dismiss()
                callback.onItemClick(view, gi)
            }
            tagFlowLayout.setOnLongClickListener { callback.onItemLongClick(position) }
            val location = IntArray(2)
            thumb.getLocationOnScreen(location)
            newPopup.showAtLocation(thumb, Gravity.NO_GRAVITY, location[0] + thumb.width, location[1])
            popupWindowPosition = position
        }
    }

    fun buildChipGroup(gi: Archive?, tagFlowLayout: ChipGroup): ChipGroup {
        val colorTag = callback.requireContext().attrColor(R.attr.tagBackgroundColor)
        val colorTagText = callback.requireContext().attrColor(R.attr.tagTextColor)
        if (gi == null) {
            val tagName = callback.requireContext().getString(R.string.lrr_no_preview_tags)
            @SuppressLint("InflateParams")
            val chip = callback.getLayoutInflater().inflate(R.layout.item_chip_tag, null) as Chip
            chip.chipBackgroundColor = ColorStateList.valueOf(colorTag)
            chip.setTextColor(colorTagText)
            if (AppearanceSettings.getShowTagTranslations()) {
                ensureEhTags()
                chip.text = TagTranslationUtil.getTagCNBody(splitNamespace(tagName), ehTags)
            } else {
                chip.text = splitNamespace(tagName).last()
            }
            tagFlowLayout.addView(chip, 0)
            return tagFlowLayout
        }
        // Walk the namespace map rather than flatTags: the translation lookup
        // needs the namespace (`series:` vs `artist:` pick different dataset
        // prefixes), and so does the tag search a tap starts.
        val translate = AppearanceSettings.getShowTagTranslations()
        if (translate) ensureEhTags()
        var index = 0
        for ((namespace, values) in gi.tags) {
            for (tagName in values) {
                @SuppressLint("InflateParams")
                val chip = callback.getLayoutInflater().inflate(R.layout.item_chip_tag, null) as Chip
                chip.chipBackgroundColor = ColorStateList.valueOf(colorTag)
                chip.setTextColor(colorTagText)
                chip.text = if (translate) {
                    TagTranslationUtil.translateValue(namespace, tagName, ehTags)
                } else {
                    tagName
                }
                val tag = tagText(namespace, tagName)
                chip.setOnClickListener { onTagClick(tag) }
                chip.setOnLongClickListener { onTagLongClick(tag) }
                tagFlowLayout.addView(chip, index++)
            }
        }

        return tagFlowLayout
    }

    fun onTagClick(tagName: String) {
        if (callback.isDrawersVisible()) {
            callback.closeDrawer(Gravity.RIGHT)
        }
        val helper = callback.getContentHelper()
        val urlBuilder = callback.getUrlBuilder()
        if (helper == null || urlBuilder == null) {
            return
        }
        popupWindowPosition = -1
        popupWindow?.dismiss()

        if (callback.isFilterOpen()) {
            urlBuilder.set(callback.buildFilterSearch(tagName), ListUrlBuilder.MODE_FILTER)
            callback.updateFilterDisplay()
        } else {
            urlBuilder.set(callback.tagKeyword(tagName))
        }

        urlBuilder.pageIndex = 0
        callback.onUpdateUrlBuilder()
        helper.refresh()
        callback.setChrome(SearchChrome.Normal)
    }

    fun onTagLongClick(tagName: String): Boolean {
        val dialog = tagDialog ?: GalleryListSceneDialog(callback.getBaseScene()).also { tagDialog = it }
        ensureEhTags()
        dialog.setTagName(tagName)
        dialog.showTagLongPressDialog(ehTags)
        return true
    }

    private fun ensureEhTags() {
        if (ehTags == null) {
            ehTags = TagTranslationDatabase.getInstance(callback.requireContext())
        }
    }
}
