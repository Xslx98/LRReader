package com.lanraragi.framework.widget.lockpattern

import android.annotation.SuppressLint
import android.graphics.Rect
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Bundle
import android.view.View
import android.view.accessibility.AccessibilityEvent
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.customview.widget.ExploreByTouchHelper
import com.lanraragi.framework.R

/**
 * What TalkBack hears from the lock pattern. Dot numbers spell out the
 * pattern, so they are spoken only into headphones, as on the system lock
 * screen; otherwise just "Dot".
 */
internal class LockPatternSpeech(private val view: View) {

    fun started() = announce(R.string.lock_pattern_started)

    fun dotAdded(number: Int) = announce(
        if (speakDotNumbers()) {
            view.context.getString(R.string.lock_pattern_dot_n_added, number)
        } else {
            view.context.getString(R.string.lock_pattern_dot_added)
        }
    )

    fun completed() = announce(R.string.lock_pattern_completed)

    fun cleared() = announce(R.string.lock_pattern_cleared)

    fun wrong() = announce(R.string.lock_pattern_wrong)

    fun speakDotNumbers(): Boolean {
        val audio = view.context.getSystemService(AudioManager::class.java) ?: return false
        return audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in PRIVATE_OUTPUTS }
    }

    fun dotDescription(number: Int): String =
        if (speakDotNumbers()) {
            view.context.getString(R.string.lock_pattern_dot_n, number)
        } else {
            view.context.getString(R.string.lock_pattern_dot)
        }

    private fun announce(text: Int) = announce(view.context.getString(text))

    /** Spoken by TalkBack; a no-op while no accessibility service is on. */
    @Suppress("DEPRECATION") // The one-off spoken update this view needs; AOSP's lock screen does the same.
    private fun announce(text: CharSequence) {
        view.announceForAccessibility(text)
    }

    private companion object {
        /** Outputs only the user hears: dot numbers may be spoken into them. */
        @SuppressLint("InlinedApi") // TYPE_BLE_HEADSET (API 31) is just never reported before it.
        val PRIVATE_OUTPUTS = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
        )
    }
}

/**
 * The dots as virtual views 1..9 for TalkBack. Drawing still happens through
 * the view's onHoverEvent, which turns explore-by-touch hovers into touches;
 * this gives each dot a node to land on and say.
 */
internal class PatternExploreHelper(
    private val host: View,
    private val speech: LockPatternSpeech,
    /** Whether the dot at (row, column) is drawn and may be shown as such. */
    private val isDrawn: (row: Int, column: Int) -> Boolean,
) : ExploreByTouchHelper(host) {
    private val bounds = Rect()

    private val cellWidth get() = (host.width - host.paddingLeft - host.paddingRight) / 3f
    private val cellHeight get() = (host.height - host.paddingTop - host.paddingBottom) / 3f

    override fun getVirtualViewAt(x: Float, y: Float): Int {
        val column = ((x - host.paddingLeft) / cellWidth).toInt()
        val row = ((y - host.paddingTop) / cellHeight).toInt()
        val inside = x >= host.paddingLeft && y >= host.paddingTop && column in 0..2 && row in 0..2
        return if (inside) row * 3 + column + 1 else INVALID_ID
    }

    override fun getVisibleVirtualViews(virtualViewIds: MutableList<Int>) {
        for (number in 1..9) virtualViewIds.add(number)
    }

    override fun onPopulateEventForVirtualView(virtualViewId: Int, event: AccessibilityEvent) {
        event.contentDescription = speech.dotDescription(virtualViewId)
    }

    override fun onPopulateNodeForVirtualView(virtualViewId: Int, node: AccessibilityNodeInfoCompat) {
        node.contentDescription = speech.dotDescription(virtualViewId)
        val row = (virtualViewId - 1) / 3
        val column = (virtualViewId - 1) % 3
        // Which dots are drawn gives the pattern away: spoken only into headphones.
        node.isSelected = isDrawn(row, column) && speech.speakDotNumbers()
        val left = (host.paddingLeft + column * cellWidth).toInt()
        val top = (host.paddingTop + row * cellHeight).toInt()
        bounds.set(left, top, (left + cellWidth).toInt(), (top + cellHeight).toInt())
        // Before the first layout the cells have no size; the helper refuses empty bounds.
        if (bounds.isEmpty) bounds.set(0, 0, 1, 1)
        @Suppress("DEPRECATION") // ExploreByTouchHelper still requires the parent bounds.
        node.setBoundsInParent(bounds)
    }

    override fun onPerformActionForVirtualView(virtualViewId: Int, action: Int, arguments: Bundle?): Boolean =
        false
}
