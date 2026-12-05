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
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.core.net.toUri
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import com.lanraragi.framework.preference.SwitchPreference
import com.lanraragi.reader.R
import com.lanraragi.reader.module.AppModule
import com.lanraragi.reader.settings.UpdateSettings
import com.lanraragi.reader.ui.LicenseActivity
import com.lanraragi.reader.ui.dialog.UpdateDialog
import com.lanraragi.reader.updater.AppUpdater
import kotlinx.coroutines.launch

class AboutFragment : BasePreferenceFragmentCompat(),
    Preference.OnPreferenceClickListener {

    private var checkUpdatePreference: Preference? = null

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        addPreferencesFromResource(R.xml.about_settings)

        val author = findPreference<Preference>(KEY_AUTHOR)
        if (author != null) {
            author.summary = getString(R.string.settings_about_author_summary).replace('$', '@')
            author.onPreferenceClickListener = this
        }

        val license = findPreference<Preference>(KEY_LICENSE)
        if (license != null) {
            license.onPreferenceClickListener = this
        }

        checkUpdatePreference = findPreference<Preference>(KEY_CHECK_FOR_UPDATES)?.apply {
            onPreferenceClickListener = this@AboutFragment
        }

        // The XML SwitchPreference carries no android:defaultValue (project convention:
        // the modular UpdateSettings object owns the default). Bind its checked state from
        // the authoritative getter so the widget reflects the real auto-check behavior on a
        // fresh install — without this the toggle renders OFF while cold-start auto-check
        // actually runs (DEFAULT_AUTO_CHECK_UPDATES = true).
        findPreference<SwitchPreference>(UpdateSettings.KEY_AUTO_CHECK_UPDATES)?.isChecked =
            UpdateSettings.getAutoCheckUpdates()
    }

    override fun onPreferenceClick(preference: Preference): Boolean {
        val key = preference.key
        val activity = activity ?: return true

        when (key) {
            KEY_AUTHOR -> emailDeveloper(activity)
            KEY_LICENSE -> {
                activity.startActivity(Intent(activity, LicenseActivity::class.java))
            }
            KEY_CHECK_FOR_UPDATES -> {
                setCheckingState(true)
                viewLifecycleOwner.lifecycleScope.launch {
                    val result = AppUpdater.update(manualChecking = true)
                    when (result) {
                        is AppUpdater.UpdateResult.NewerAvailable ->
                            UpdateDialog.showUpdateDialog(activity, result.release)
                        AppUpdater.UpdateResult.UpToDate ->
                            Toast.makeText(activity, R.string.update_to_date, Toast.LENGTH_LONG).show()
                        AppUpdater.UpdateResult.NetworkError ->
                            UpdateDialog.showCheckFailDialog(activity)
                        AppUpdater.UpdateResult.Skipped -> Unit  // lock busy — silent re-tap will retry
                    }
                    setCheckingState(false)
                }
            }
            else -> return false
        }
        return true
    }

    private fun emailDeveloper(activity: Activity) {
        val intent = Intent(Intent.ACTION_SENDTO, "mailto:${AppModule.getDeveloperEmail()}".toUri())
            .putExtra(Intent.EXTRA_SUBJECT, "About LR Reader")
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, com.lanraragi.framework.R.string.error_cant_find_activity, Toast.LENGTH_SHORT).show()
        }
    }

    private fun setCheckingState(checking: Boolean) {
        checkUpdatePreference?.apply {
            isEnabled = !checking
            summary = if (checking) {
                getString(R.string.settings_about_check_for_updates_in_progress)
            } else {
                getString(R.string.settings_about_check_for_updates_summary)
            }
        }
    }

    companion object {
        private const val KEY_AUTHOR = "author"
        private const val KEY_LICENSE = "license"
        private const val KEY_CHECK_FOR_UPDATES = "check_for_updates"
    }
}
