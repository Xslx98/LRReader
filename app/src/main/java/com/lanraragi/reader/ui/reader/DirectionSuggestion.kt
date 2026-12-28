package com.lanraragi.reader.ui.reader

import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import androidx.appcompat.widget.AppCompatButton
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import com.lanraragi.reader.settings.DirectionDefaults

/** Called once, synchronously, when a manual tap opens the menu. No incoming result can show it. */
internal class DirectionSuggestion(private val root: FrameLayout) {
    private var panel: View? = null

    fun hide() {
        panel?.let { root.removeView(it) }
        panel = null
    }

    fun show(book: ReaderBookSettings, gallery: GalleryView, apply: () -> Unit) {
        val anchor = gallery.currentScrollPosition
        if (anchor.page < 0 || panel != null) return
        val bar = root.findViewById<View>(R.id.reader_top_bar)
        if (bar.bottom <= 0 || !bar.isLaidOut) return
        val session = book.directionSession ?: return
        val target = book.offer() ?: return
        val context = root.context
        val row = LinearLayout(context)
        val scroll = HorizontalScrollView(context).apply {
            setBackgroundResource(R.color.gallery_top_bar_background)
            addView(row)
        }
        panel = scroll
        val labels = context.resources.getStringArray(R.array.reading_direction_entries)
        fun button(title: String, action: () -> Unit) {
            row.addView(AppCompatButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                text = title
                setTextColor(android.graphics.Color.WHITE)
                setOnClickListener { action() }
            })
        }
        fun select(value: Int?) {
            session.choose(value)
            apply()
            gallery.setCurrentPageScrollFraction(anchor.page, anchor.fraction.coerceIn(0f, 1f))
        }
        button(context.getString(R.string.direction_try, labels[target])) {
            select(target)
            row.removeAllViews()
            button(context.getString(R.string.direction_again)) { select(null); hide() }
        }
        button(context.getString(R.string.direction_mute)) {
            session.muted = true
            book.save(mapOf("comic_mute" to 1))
            hide()
        }
        button(context.getString(R.string.direction_all)) {
            DirectionDefaults(Settings.getPreferences()).muted = true
            hide()
        }
        root.addView(scroll, FrameLayout.LayoutParams(-1, -2).apply { topMargin = bar.bottom })
    }
}
