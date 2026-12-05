package com.lanraragi.reader.ui.reader

import android.content.Context
import com.lanraragi.reader.R
import java.text.NumberFormat

/**
 * The values the reader's two sliders show, in Settings and in the reader's
 * settings dialog: the auto-page interval in seconds and the custom
 * lightness, 0..200, as a percentage of its range.
 */
object ReaderSliderValues {

    private const val LIGHTNESS_MAX = 200.0

    fun transferTime(context: Context, seconds: Int): String =
        context.getString(R.string.settings_read_auto_transfer_time_value, seconds)

    fun lightness(context: Context, lightness: Int): String {
        val locale = context.resources.configuration.locales[0]
        return NumberFormat.getPercentInstance(locale).format(lightness.coerceIn(0, 200) / LIGHTNESS_MAX)
    }
}
