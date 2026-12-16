package com.lanraragi.reader.widget

import android.app.Activity
import android.view.ContextThemeWrapper
import android.widget.EditText
import com.lanraragi.reader.R
import com.lanraragi.reader.Settings
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A picked tag is written the way the list behind the bar searches. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class SearchBarPickTagTest {

    private lateinit var bar: SearchBar
    private val query get() = bar.findViewById<EditText>(R.id.search_edit_text).text.toString()

    @Before
    fun setUp() {
        Settings.initialize(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        bar = SearchBar(ContextThemeWrapper(activity, R.style.AppTheme_Main))
        activity.setContentView(bar)
        bar.setText("naru")
    }

    @Test
    fun aServerSearchGetsTheExactTerm() {
        bar.pickTag("series:naruto", "naru")

        assertEquals("series:naruto$", query)
    }

    /** The downloads and the tankoubons are filtered in the app, which knows no `$`. */
    @Test
    fun aLocalSearchGetsThePlainTag() {
        bar.searchesLocally = true
        bar.pickTag("series:naruto", "naru")

        assertEquals("series:naruto", query)
    }
}
