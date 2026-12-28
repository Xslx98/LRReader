package com.lanraragi.reader.ui.reader

import android.view.Menu
import android.view.View
import android.widget.TextView
import androidx.annotation.ArrayRes
import androidx.appcompat.widget.PopupMenu
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.isVisible
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.reader.R
import com.lanraragi.reader.settings.ReadingSettings

/**
 * The reader's top bar, shown together with the bottom slider as one menu:
 * back, the archive (or tank) title, the current page, and quick choices for
 * the reading direction and screen rotation next to the full settings dialog.
 *
 * [memberTitleAt] names the tank member holding a 0-indexed page; it returns
 * null outside tank sessions.
 */
class ReaderTopBar(
    root: View,
    private val callback: Callback,
    private val memberTitleAt: (Int) -> String?,
) {

    interface Callback {
        fun onTopBarBack()
        fun onTopBarSettings()
        fun direction(): Int = ReadingSettings.getReadingDirection()
        fun canFollow(): Boolean = false
        fun followDirection() = Unit
        fun chooseDirection(value: Int) = ReadingSettings.putReadingDirection(value)

        /** A quick choice stored a new reading setting; apply the stored settings. */
        fun onTopBarSettingChanged()

        /** A choice popup opened (true) or closed (false); the menu must stay up meanwhile. */
        fun onTopBarPopup(open: Boolean)

        /** "Shift pairing by one", offered while two pages can share the screen. */
        fun onTopBarShiftPairing()
    }

    private val title: TextView = root.findViewById(R.id.reader_top_bar_title)
    private val subtitle: TextView = root.findViewById(R.id.reader_top_bar_subtitle)
    private val shift: View = root.findViewById(R.id.reader_top_bar_shift)

    init {
        root.findViewById<View>(R.id.reader_top_bar_back).setOnClickListener { callback.onTopBarBack() }
        root.findViewById<View>(R.id.reader_top_bar_settings).setOnClickListener { callback.onTopBarSettings() }
        shift.setOnClickListener { callback.onTopBarShiftPairing() }
        root.findViewById<View>(R.id.reader_top_bar_direction).setOnClickListener { anchor ->
            showChoices(anchor, R.array.reading_direction_entries, callback.direction()) {
                callback.chooseDirection(GalleryView.sanitizeLayoutMode(it))
            }
        }
        root.findViewById<View>(R.id.reader_top_bar_rotation).setOnClickListener { anchor ->
            showChoices(anchor, R.array.screen_rotation_entries, ReadingSettings.getScreenRotation()) {
                ReadingSettings.putScreenRotation(it)
            }
        }
        // Stable insets: the bar keeps its height whether the system bars
        // are showing yet or still sliding in with it.
        ViewCompat.setOnApplyWindowInsetsListener(root) { v, insets ->
            val bars = insets.getInsetsIgnoringVisibility(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            v.setPadding(bars.left, bars.top, bars.right, 0)
            insets
        }
    }

    /** The shift action shows only while two-page spreads are on. */
    fun setShiftShown(shown: Boolean) {
        shift.isVisible = shown
    }

    fun setTitle(text: CharSequence?) {
        title.text = text
    }

    /**
     * "Page 3 / 40" ("Page 3-4 / 40" for a spread, "Page 3 / 40 · 1/2" for
     * the first half of a split page), with the tank member's title in tank
     * sessions.
     */
    fun setPage(index: Int, last: Int, size: Int, half: Int = GalleryView.HALF_WHOLE) {
        if (size <= 0 || index < 0) {
            subtitle.text = null
            return
        }
        val res = subtitle.resources
        val page = if (last > index) {
            res.getString(R.string.reader_top_bar_pages, index + 1, last + 1, size)
        } else if (half != GalleryView.HALF_WHOLE) {
            res.getString(R.string.reader_top_bar_page, index + 1, size) + " · $half/2"
        } else {
            res.getString(R.string.reader_top_bar_page, index + 1, size)
        }
        val member = memberTitleAt(index)
        subtitle.text = if (member.isNullOrEmpty()) {
            page
        } else {
            res.getString(R.string.reader_top_bar_tank_page, page, member)
        }
    }

    /** A single-choice popup over [entries]; item ids are the entry positions + 1. */
    private fun showChoices(anchor: View, @ArrayRes entries: Int, checked: Int, store: (Int) -> Unit) {
        val popup = PopupMenu(anchor.context, anchor)
        anchor.resources.getStringArray(entries).forEachIndexed { position, label ->
            popup.menu.add(Menu.NONE, position + 1, position, label)
        }
        if (entries == R.array.reading_direction_entries && callback.canFollow()) {
            popup.menu.add(Menu.NONE, 100, 99, R.string.book_inherited)
        }
        popup.menu.setGroupCheckable(Menu.NONE, true, true)
        popup.menu.findItem(checked + 1)?.isChecked = true
        popup.setOnMenuItemClickListener { item ->
            val position = item.itemId - 1
            if (position != checked || entries == R.array.reading_direction_entries) {
                if (item.itemId == 100) callback.followDirection() else {
                    store(position)
                    callback.onTopBarSettingChanged()
                }
            }
            true
        }
        popup.setOnDismissListener { callback.onTopBarPopup(false) }
        callback.onTopBarPopup(true)
        popup.show()
    }
}
