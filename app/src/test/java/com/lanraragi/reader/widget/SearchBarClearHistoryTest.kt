package com.lanraragi.reader.widget

import android.app.Activity
import android.content.DialogInterface
import android.view.ContextThemeWrapper
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ListView
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper

/**
 * The recent-history suggestion list ends with a "Clear search history" row
 * that, after a confirmation, clears the whole history through
 * [SearchBar.HistoryStore.clear]. It appears only on an empty query (it
 * clears everything, not just prefix matches) and only when there is history.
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

    private val clearLabel: String
        get() = ApplicationProvider.getApplicationContext<android.content.Context>()
            .getString(R.string.settings_privacy_clear_search_history)

    @Before
    fun setUp() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
    }

    private fun newSearchBar(store: FakeStore, text: String = ""): SearchBar {
        val bar = SearchBar(
            ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme_Main)
        )
        bar.setHistoryStore(store)
        bar.setText(text)
        bar.refreshSuggestions()
        return bar
    }

    private fun SearchBar.list() = findViewById<ListView>(R.id.search_bar_list)

    private fun SearchBar.rowTexts(): List<String> {
        val list = list()
        val parent = FrameLayout(context)
        return (0 until list.adapter.count).map { i ->
            list.adapter.getView(i, null, parent)
                .findViewById<TextView>(R.id.hintView).text.toString()
        }
    }

    @Test
    fun `empty query with history ends with the clear row`() {
        val bar = newSearchBar(FakeStore("b", "a"))

        assertEquals(listOf("b", "a", clearLabel), bar.rowTexts())
    }

    @Test
    fun `no clear row without history or while typing`() {
        assertEquals(emptyList<String>(), newSearchBar(FakeStore()).rowTexts())
        assertEquals(listOf("abc"), newSearchBar(FakeStore("abc", "x"), text = "a").rowTexts())
    }

    @Test
    fun `confirming the dialog clears the store and the list`() {
        val store = FakeStore("b", "a")
        val bar = newSearchBar(store)
        val list = bar.list()

        list.performItemClick(null, 2, 2L)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertNotNull(dialog)
        dialog.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()

        assertEquals(1, store.clears)
        assertEquals(emptyList<String>(), bar.rowTexts())
    }

    @Test
    fun `leaving the screen dismisses an open dialog without clearing`() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        val store = FakeStore("b", "a")
        val bar = SearchBar(ContextThemeWrapper(activity, R.style.AppTheme_Main))
        activity.setContentView(bar)
        bar.setHistoryStore(store)
        bar.refreshSuggestions()

        bar.list().performItemClick(null, 2, 2L)
        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        assertTrue(dialog.isShowing)
        (bar.parent as ViewGroup).removeView(bar)

        assertFalse(dialog.isShowing)
        assertEquals(0, store.clears)
    }

    @Test
    fun `cancelling the dialog keeps the history`() {
        val store = FakeStore("b", "a")
        val bar = newSearchBar(store)

        bar.list().performItemClick(null, 2, 2L)
        (ShadowDialog.getLatestDialog() as AlertDialog)
            .getButton(DialogInterface.BUTTON_NEGATIVE).performClick()
        ShadowLooper.idleMainLooper()

        assertEquals(0, store.clears)
        assertEquals(listOf("b", "a", clearLabel), bar.rowTexts())
    }
}
