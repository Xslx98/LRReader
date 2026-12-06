package com.lanraragi.reader.ui.fragment

import android.os.Bundle
import android.view.View
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceScreen
import com.lanraragi.reader.R
import com.lanraragi.reader.ui.SettingsActivity

class SettingsHeaders : PreferenceFragmentCompat() {

    private var activity: SettingsActivity? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.settings_headers, rootKey)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // The decoration groups adapter rows, which are the visible headers.
        val screen = preferenceScreen
        val count = (0 until screen.preferenceCount).count { screen.getPreference(it).isVisible }
        check(GROUP_SIZES.sum() == count) { "settings_headers shows $count rows; regroup GROUP_SIZES" }
        // The cards draw their own inset dividers.
        setDivider(null)
        listView.addItemDecoration(GroupedCardDecoration(view.context, GROUP_SIZES))
    }

    override fun onDisplayPreferenceDialog(preference: Preference) {
        super.onDisplayPreferenceDialog(preference)
    }

    override fun onNavigateToScreen(preferenceScreen: PreferenceScreen) {
        super.onNavigateToScreen(preferenceScreen)
    }

    override fun onPreferenceTreeClick(preference: Preference): Boolean {
        if (activity == null) {
            activity = getActivity() as? SettingsActivity
        }
        activity?.let { act ->
            val actionBar = act.supportActionBar
            if (actionBar != null) {
                actionBar.title = preference.title
            } else {
                act.title = preference.title
            }
        }
        preference.onPreferenceChangeListener =
            Preference.OnPreferenceChangeListener { _, _ -> false }
        return super.onPreferenceTreeClick(preference)
    }

    private companion object {
        /** Display, Read, Download on one card; Privacy, Advanced, About on the other. */
        val GROUP_SIZES = intArrayOf(3, 3)
    }
}
