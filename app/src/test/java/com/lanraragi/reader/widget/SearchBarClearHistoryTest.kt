package com.lanraragi.reader.widget

import android.app.Activity
import android.content.DialogInterface
import android.graphics.drawable.ColorDrawable
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.view.accessibility.AccessibilityManager
import android.widget.ImageView
import androidx.appcompat.app.AlertDialog
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * While the recent-history list is on screen (list showing, empty query,
 * history present) the bar's right icon clears the search history, after a
 * confirmation; otherwise it is the scene's icon (the ✕ that clears the text).
 * After the ✕ empties the field the switch waits
 * [SearchBar.CLEAR_HISTORY_SWITCH_DELAY_MS], so a quick second tap still lands
 * on the ✕.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class SearchBarClearHistoryTest {

    private class FakeStore(vararg initial: String) : SearchBar.HistoryStore {
        var entries = initial.toList()
        var clears = 0
        override fun recent(limit: Int) = entries.take(limit)
        override fun matching(prefix: String, limit: Int) =
            entries.filter { it.startsWith(prefix) && it != prefix }.take(limit)
        override fun record(query: String) = Unit
        override fun delete(query: String) { entries = entries - query }
        override fun clear() { entries = emptyList(); clears++ }
    }

    /** Like the gallery list: in a search state the right icon clears the text. */
    private inner class ClearingHelper : SearchBar.Helper {
        var rightClicks = 0
        override fun onClickTitle() = Unit
        override fun onClickLeftIcon() = Unit
        override fun onClickRightIcon() { rightClicks++; bar.setText("") }
        override fun onSearchEditTextClick() = Unit
        override fun onApplySearch(query: String) = Unit
        override fun onSearchEditTextBackPressed() = Unit
    }

    private lateinit var activity: Activity
    private lateinit var bar: SearchBar
    private lateinit var helper: ClearingHelper
    private val cross = ColorDrawable()
    private val plus = ColorDrawable()

    private val action: ImageView get() = bar.findViewById(R.id.search_action)
    private val clearHistoryLabel get() = activity.getString(R.string.settings_privacy_clear_search_history)
    private val clearSearchLabel get() = activity.getString(R.string.cd_clear_search)

    @Before
    fun setUp() {
        Settings.initialize(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        bar = SearchBar(ContextThemeWrapper(activity, R.style.AppTheme_Main))
        activity.setContentView(bar)
        helper = ClearingHelper()
        bar.setHelper(helper)
        // Like GalleryStateHelper: the scene (re)sets the ✕ and its description
        // after every state change, i.e. after the bar rebuilt its suggestions.
        bar.setOnStateChangeListener(object : SearchBar.OnStateChangeListener {
            override fun onStateChange(searchBar: SearchBar, newState: Int, oldState: Int, animation: Boolean) {
                if (newState != SearchBar.STATE_NORMAL) {
                    searchBar.setRightDrawable(cross)
                    searchBar.setRightIconContentDescription(R.string.cd_clear_search)
                } else {
                    searchBar.setRightDrawable(plus)
                    searchBar.setRightIconContentDescription(R.string.search)
                }
            }
        })
    }

    private fun open(store: FakeStore?, text: String = "") {
        bar.setHistoryStore(store)
        bar.setText(text)
        bar.setState(SearchBar.STATE_SEARCH_LIST, false)
    }

    private fun assertClearHistoryIcon() {
        assertEquals(clearHistoryLabel, action.contentDescription)
        assertNotSame(cross, action.drawable)
    }

    private fun assertCross() {
        assertEquals(clearSearchLabel, action.contentDescription)
        assertSame(cross, action.drawable)
    }

    private fun idle(ms: Long) = ShadowLooper.idleMainLooper(ms, java.util.concurrent.TimeUnit.MILLISECONDS)

    @Test
    fun `opening on an empty query with history shows clear history at once`() {
        open(FakeStore("b", "a"))

        assertClearHistoryIcon()
    }

    @Test
    fun `confirming clears the history and brings the cross back`() {
        val store = FakeStore("b", "a")
        open(store)

        action.performClick()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()

        assertEquals(1, store.clears)
        assertEquals(0, helper.rightClicks)
        assertCross()
    }

    @Test
    fun `cancelling keeps the history and the icon`() {
        val store = FakeStore("b", "a")
        open(store)

        action.performClick()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()

        assertEquals(0, store.clears)
        assertClearHistoryIcon()
    }

    @Test
    fun `a second tap while the dialog is up opens no second dialog`() {
        open(FakeStore("b", "a"))

        action.performClick()
        val first = ShadowDialog.getLatestDialog()
        action.performClick()

        assertSame(first, ShadowDialog.getLatestDialog())
    }

    @Test
    fun `with text the icon is the cross and clears the text`() {
        open(FakeStore("abc", "x"), text = "a")
        assertCross()

        action.performClick()

        assertEquals(1, helper.rightClicks)
        assertEquals("", bar.findViewById<android.widget.TextView>(R.id.search_edit_text).text.toString())
    }

    @Test
    fun `after the cross empties the field the switch waits, so a quick second tap is harmless`() {
        val store = FakeStore("abc", "x")
        open(store, text = "a")

        action.performClick()
        assertCross()
        bar.refreshSuggestions() // e.g. tag cache warmed: must not cut the wait short
        idle(SearchBar.CLEAR_HISTORY_SWITCH_DELAY_MS - 50)
        assertCross()
        action.performClick() // the quick second tap: still the ✕, a no-op here
        assertEquals(0, store.clears)
        assertTrue(ShadowDialog.getShownDialogs().isEmpty())

        idle(50)
        assertClearHistoryIcon()
    }

    @Test
    fun `typing again during the wait cancels the switch`() {
        open(FakeStore("abc", "x"), text = "a")

        action.performClick()
        bar.setText("b")
        idle(SearchBar.CLEAR_HISTORY_SWITCH_DELAY_MS * 2)

        assertCross()
    }

    @Test
    fun `no history or no history store keeps the cross`() {
        open(FakeStore())
        assertCross()

        bar.setHistoryStore(null)
        assertCross()
    }

    @Test
    fun `leaving the list for the plain search state restores the cross`() {
        open(FakeStore("b", "a"))
        assertClearHistoryIcon()

        bar.setState(SearchBar.STATE_SEARCH, false)

        assertCross()
    }

    @Test
    fun `a history refresh that fills the snapshot switches the icon`() {
        val store = FakeStore()
        open(store)
        assertCross()

        store.entries = listOf("late")
        bar.refreshSuggestions()

        assertClearHistoryIcon()
    }

    @Test
    fun `closing the bar from the mode shows the scene's normal icon`() {
        open(FakeStore("b", "a"))
        assertClearHistoryIcon()

        bar.setState(SearchBar.STATE_NORMAL, false)

        assertSame(plus, action.drawable)
        assertEquals(activity.getString(R.string.search), action.contentDescription)
    }

    @Test
    fun `a switch pending at detach does not fire while detached and resumes on reattach`() {
        open(FakeStore("abc", "x"), text = "a")
        action.performClick()
        val parent = bar.parent as ViewGroup

        parent.removeView(bar)
        idle(SearchBar.CLEAR_HISTORY_SWITCH_DELAY_MS * 2)
        assertCross()

        parent.addView(bar)
        assertClearHistoryIcon()
    }

    @Test
    fun `with TalkBack, emptying the field via the cross moves focus to the field`() {
        val am = activity.getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as AccessibilityManager
        shadowOf(am).setEnabled(true)
        shadowOf(am).setTouchExplorationEnabled(true)
        open(FakeStore("abc", "x"), text = "a")
        val edit = bar.findViewById<android.view.View>(R.id.search_edit_text)
        assertFalse(edit.createAccessibilityNodeInfo().isAccessibilityFocused)

        action.performClick()

        assertTrue(edit.createAccessibilityNodeInfo().isAccessibilityFocused)
    }

    @Test
    fun `leaving the screen dismisses an open dialog without clearing`() {
        val store = FakeStore("b", "a")
        open(store)

        action.performClick()
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        (bar.parent as ViewGroup).removeView(bar)

        assertFalse(dialog.isShowing)
        assertEquals(0, store.clears)
    }
}
