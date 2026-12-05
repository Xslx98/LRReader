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

import android.app.Activity
import android.os.Bundle
import androidx.preference.Preference
import com.lanraragi.reader.LRReaderApplication
import com.lanraragi.reader.R
import com.lanraragi.reader.tagtranslation.TagTranslationDatabase
import com.lanraragi.reader.settings.AppearanceSettings

class AppearanceFragment : BasePreferenceFragmentCompat(),
    Preference.OnPreferenceChangeListener {

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.appearance_settings)

        val theme = findPreference<Preference>(AppearanceSettings.KEY_THEME)
        val themeAutoSwitch = findPreference<Preference>(AppearanceSettings.KEY_THEME_AUTO_SWITCH)
        val listMode = findPreference<Preference>(AppearanceSettings.KEY_LIST_MODE)
        val tagTranslations = findPreference<Preference>(AppearanceSettings.KEY_SHOW_TAG_TRANSLATIONS)
        val appLanguage = findPreference<Preference>(AppearanceSettings.KEY_APP_LANGUAGE)

        theme?.onPreferenceChangeListener = this
        themeAutoSwitch?.onPreferenceChangeListener = this
        listMode?.onPreferenceChangeListener = this
        tagTranslations?.onPreferenceChangeListener = this
        appLanguage?.onPreferenceChangeListener = this
    }

    override fun onPreferenceChange(preference: Preference, newValue: Any?): Boolean {
        when (preference.key) {
            AppearanceSettings.KEY_THEME -> (requireActivity().application as LRReaderApplication).recreate()
            AppearanceSettings.KEY_LIST_MODE -> requireActivity().setResult(Activity.RESULT_OK)
            AppearanceSettings.KEY_THEME_AUTO_SWITCH -> if (java.lang.Boolean.TRUE == newValue) {
                // Preserves a currently-selected BLACK (the old code stomped it
                // with DARK whenever the system was dark at enable time).
                // The system's mode, not this context's: see isSystemInDarkMode.
                AppearanceSettings.syncThemeWithSystem(AppearanceSettings.isSystemInDarkMode())
                (requireActivity().application as LRReaderApplication).recreate()
            }
            AppearanceSettings.KEY_APP_LANGUAGE -> {
                (newValue as? String)?.let(::restartForLanguage)
                // Persisted by restartForLanguage, not by the preference.
                return false
            }
            AppearanceSettings.KEY_SHOW_TAG_TRANSLATIONS -> if (java.lang.Boolean.TRUE == newValue) {
                // The dataset is only fetched while translations are on (audit
                // C26): fetch it now rather than on the next launch. Posted so the
                // new value is persisted before update() reads it.
                val appContext = requireContext().applicationContext
                listView.post { TagTranslationDatabase.update(appContext) }
            }
        }
        return true
    }

    /**
     * A language change must refresh the application-context strings behind
     * GetText / notifications / services, which only re-resolve their locale
     * when attachBaseContext runs on a fresh process. An activity recreate()
     * cannot do that, so restart the whole process. Persist the new value
     * first (synchronously, batched with the route mark that brings the
     * fresh process back to this screen) so the fresh process reads it
     * in attachBaseContext. On API 33+ the system's per-app language
     * gets the new value before the restart as well.
     */
    private fun restartForLanguage(language: String) {
        AppearanceSettings.putAppLanguageForRestart(language)
        AppearanceSettings.mirrorAppLanguageToSystem(requireContext(), language)
        (requireActivity().application as LRReaderApplication).restart()
    }
}
