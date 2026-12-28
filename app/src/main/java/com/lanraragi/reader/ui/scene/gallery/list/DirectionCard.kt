package com.lanraragi.reader.ui.scene.gallery.list

import android.content.Intent
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.AppCompatButton
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import com.lanraragi.reader.module.AppModule
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.settings.AppLockGate
import com.lanraragi.reader.settings.DirectionDefaults
import com.lanraragi.reader.ui.SettingsActivity

/** Dock below the list. Never overlay a gallery or take focus. */
internal class DirectionCard(private val root: FrameLayout) {
    private val context get() = root.context
    private val defaults = DirectionDefaults(Settings.getPreferences())
    private var panel: LinearLayout? = null

    fun refresh(home: Boolean) {
        val safe = home && root.isShown && root.hasWindowFocus() && !AppLockGate.isLocked() &&
            ServerSession.getActiveProfileId() > 0 && AppModule.bootProfileLoadError.value == null &&
            AppModule.databaseResetNotice.value == null
        if (!safe || !defaults.card(System.currentTimeMillis(), DirectionDefaults.session)) {
            hide()
        } else if (panel == null) {
            show()
        }
    }

    private fun hide() {
        val view = panel ?: return
        panel = null
        root.removeView(view)
        inset(0)
    }

    private fun inset(height: Int) {
        val list = root.findViewById<View>(R.id.content_layout)
        val params = list.layoutParams as FrameLayout.LayoutParams
        if (params.bottomMargin != height) {
            params.bottomMargin = height
            list.layoutParams = params
        }
    }

    private fun show() {
        val card = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        panel = card
        val pad = (16 * context.resources.displayMetrics.density).toInt()
        card.addView(TextView(context).apply {
            setText(R.string.direction_card)
            setPadding(pad, pad / 2, pad, 0)
        })
        val buttons = LinearLayout(context)
        fun action(label: Int, block: () -> Unit) {
            buttons.addView(AppCompatButton(context, null, androidx.appcompat.R.attr.borderlessButtonStyle).apply {
                setText(label)
                setOnClickListener { block(); hide() }
            })
        }
        action(R.string.direction_enable) { defaults.choose(true) }
        action(R.string.settings) {
            context.startActivity(Intent(context, SettingsActivity::class.java).putExtra(SettingsActivity.KEY_INITIAL_SCREEN, "direction"))
        }
        action(R.string.direction_later) { defaults.snooze(System.currentTimeMillis()) }
        action(R.string.direction_retire) { defaults.retire() }
        card.addView(HorizontalScrollView(context).apply { addView(buttons) })
        card.addOnLayoutChangeListener { view, _, _, _, _, _, _, _, _ -> if (view === panel) inset(view.height) }
        root.addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM))
    }
}
