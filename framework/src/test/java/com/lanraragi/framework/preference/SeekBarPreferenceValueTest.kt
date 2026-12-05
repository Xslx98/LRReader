package com.lanraragi.framework.preference

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.SeekBar
import android.widget.TextView
import androidx.preference.PreferenceViewHolder
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** A [SeekBarPreference] with a value formatter shows its value and follows the drag. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SeekBarPreferenceValueTest {

    private val context = ContextThemeWrapper(
        ApplicationProvider.getApplicationContext(),
        androidx.appcompat.R.style.Theme_AppCompat_Light,
    )

    private fun bind(preference: SeekBarPreference): View {
        val view = LayoutInflater.from(context).inflate(R.layout.preference_widget_seekbar, null)
        preference.onBindViewHolder(PreferenceViewHolder.createInstanceForTests(view))
        return view
    }

    private fun preference(formatter: ((Int) -> CharSequence)?) = SeekBarPreference(context).apply {
        isPersistent = false
        max = 10
        progress = 3
        valueFormatter = formatter
    }

    @Test
    fun theValueIsShownAndFollowsTheDrag() {
        val preference = preference { "$it s" }
        val view = bind(preference)
        val value = view.findViewById<TextView>(R.id.seekbar_value)
        assertEquals(View.VISIBLE, value.visibility)
        assertEquals("3 s", value.text.toString())

        val seekBar = view.findViewById<SeekBar>(R.id.seekbar)
        preference.onStartTrackingTouch(seekBar)
        seekBar.progress = 7
        preference.onProgressChanged(seekBar, 7, true)
        assertEquals("while dragging", "7 s", value.text.toString())
        preference.onStopTrackingTouch(seekBar)
        assertEquals(7, preference.progress)
    }

    @Test
    fun aDisabledPreferenceDimsItsValue() {
        val preference = preference { "$it s" }
        assertEquals(1f, bind(preference).findViewById<TextView>(R.id.seekbar_value).alpha)

        preference.isEnabled = false

        val alpha = bind(preference).findViewById<TextView>(R.id.seekbar_value).alpha
        assertTrue("alpha $alpha", alpha < 1f)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE) // Real text widths, so the title is wider than the row.
    fun aLongTitleStopsBeforeTheValue() {
        val preference = preference { "$it s" }.apply {
            title = "Automatische Seitenwechsel-Verzögerung beim Lesen im Lesemodus"
        }
        val view = bind(preference)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(WIDTH, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        view.layout(0, 0, WIDTH, view.measuredHeight)

        val title = view.findViewById<TextView>(android.R.id.title)
        val value = view.findViewById<TextView>(R.id.seekbar_value)
        assertTrue("title ${title.width} px wide", title.width > 0)
        assertTrue("title ends at ${title.right}, value starts at ${value.left}", title.right <= value.left)
    }

    @Test
    fun withoutAFormatterNoValueIsShown() {
        val view = bind(preference(null))
        assertEquals(View.GONE, view.findViewById<TextView>(R.id.seekbar_value).visibility)
    }

    private companion object {
        const val WIDTH = 480
    }
}
