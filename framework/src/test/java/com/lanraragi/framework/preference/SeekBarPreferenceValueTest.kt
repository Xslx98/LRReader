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
    fun withoutAFormatterNoValueIsShown() {
        val view = bind(preference(null))
        assertEquals(View.GONE, view.findViewById<TextView>(R.id.seekbar_value).visibility)
    }
}
