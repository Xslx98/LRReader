/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.lanraragi.reader.ui.fragment

import android.os.Bundle
import android.widget.Toast
import androidx.preference.Preference
import com.lanraragi.framework.preference.SeekBarPreference
import com.lanraragi.reader.R
import com.lanraragi.reader.settings.GuideSettings
import com.lanraragi.reader.settings.ReadingSettings
import com.lanraragi.reader.ui.reader.ReaderSliderValues

class ReadFragment : BasePreferenceFragmentCompat() {

    /**
     * 设置->阅读界面
     * xml/read_settings.xml
     */
    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.read_settings)

        if (com.lanraragi.reader.reading.ReadingDirections.AVAILABLE) {
            val old = requireNotNull(findPreference<Preference>(ReadingSettings.KEY_READING_DIRECTION))
            val group = requireNotNull(old.parent)
            group.removePreference(old)
            group.addPreference(Preference(requireContext()).apply {
                order = old.order
                title = old.title
                isIconSpaceReserved = false
                setOnPreferenceClickListener {
                    parentFragmentManager.beginTransaction().replace(R.id.settings, DirectionFragment())
                        .addToBackStack(null).commit()
                    true
                }
            })
        }

        val context = requireContext()
        findPreference<SeekBarPreference>(ReadingSettings.KEY_START_TRANSFER_TIME)?.valueFormatter =
            { ReaderSliderValues.transferTime(context, it) }
        findPreference<SeekBarPreference>(ReadingSettings.KEY_SCREEN_LIGHTNESS)?.valueFormatter =
            { ReaderSliderValues.lightness(context, it) }
        findPreference<Preference>(KEY_SHOW_GESTURE_GUIDE)?.setOnPreferenceClickListener {
            GuideSettings.putGuideGallery(true)
            Toast.makeText(context, R.string.settings_read_show_guide_done, Toast.LENGTH_SHORT).show()
            true
        }
    }

    companion object {
        const val KEY_SHOW_GESTURE_GUIDE = "show_gesture_guide"
    }
}
