package com.lanraragi.reader.ui.fragment

import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import androidx.preference.PreferenceScreen
import androidx.preference.SwitchPreferenceCompat
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.settings.DirectionDefaults
import com.lanraragi.reader.settings.ReadingSettings
import com.lanraragi.reader.ui.SettingsActivity
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.launch

class DirectionFragment : BasePreferenceFragmentCompat() {
    private val prefs get() = Settings.getPreferences()
    private val defaults get() = DirectionDefaults(prefs)
    private val labels get() = resources.getStringArray(R.array.reading_direction_entries)
    private var dialog: AlertDialog? = null
        set(value) {
            field?.dismiss()
            field = value
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) = render()

    override fun onResume() {
        super.onResume()
        (activity as SettingsActivity).setSettingsTitle(R.string.settings_read_reading_direction)
        render()
    }

    override fun onDestroyView() {
        dialog?.dismiss()
        dialog = null
        super.onDestroyView()
    }

    private fun render() {
        val mapping = ReadingSettings.directionMapping()
        val screen = preferenceManager.createPreferenceScreen(requireContext())
        screen.toggle(R.string.direction_auto, mapping.enabled) {
            defaults.choose(it)
            view?.post { if (view != null) render() }
        }
        if (!mapping.enabled) {
            screen.pick(R.string.book_inherited, labels, mapping.legacy) {
                ReadingSettings.putReadingDirection(it)
            }
        } else {
            screen.pick(R.string.direction_ordinary, labels, mapping.ordinary) { defaults.ordinary(it) }
            screen.pick(R.string.direction_strip, labels, mapping.strip) { defaults.strip(it) }
            screen.pick(R.string.direction_unknown, arrayOf(getString(R.string.direction_follow)) + labels,
                (mapping.fallback ?: -1) + 1) { defaults.fallback(it - 1) }
            screen.toggle(R.string.direction_suggestions, !defaults.muted) { defaults.muted = !it }
            val network = intArrayOf(R.string.direction_wifi, R.string.direction_any, R.string.direction_never)
            screen.pick(R.string.direction_network, Array(3) { getString(network[it]) }, defaults.policy) {
                defaults.policy = it
            }
            screen.action(R.string.direction_rules) {
                parentFragmentManager.beginTransaction().replace(R.id.settings, DirectionRulesFragment())
                    .addToBackStack(null).commit()
            }
            screen.action(R.string.direction_clear) { row ->
                viewLifecycleOwner.lifecycleScope.launch {
                    row.isEnabled = false
                    val result = kotlinx.coroutines.withContext(ServiceRegistry.coroutineModule.ioDispatcher) {
                        suspendRunCatching { ServiceRegistry.dataModule.readingDirections?.clear() }
                    }
                    row.setSummary(if (result.isSuccess) R.string.tank_op_done else R.string.download_state_failed)
                    row.isEnabled = true
                }
            }
        }
        preferenceScreen = screen
    }

    private fun PreferenceScreen.toggle(label: Int, checked: Boolean, change: (Boolean) -> Unit) {
        addPreference(SwitchPreferenceCompat(context).apply {
            setTitle(label)
            isPersistent = false
            isChecked = checked
            setOnPreferenceChangeListener { _, value ->
                change(value as Boolean)
                true
            }
        })
    }

    private fun PreferenceScreen.pick(label: Int, items: Array<String>, selected: Int, change: (Int) -> Unit) {
        action(label) {
            dialog = AlertDialog.Builder(requireContext()).setTitle(label)
                .setSingleChoiceItems(items, selected) { chooser, index ->
                    defaults.retire()
                    change(index)
                    chooser.dismiss()
                    render()
                }.setNegativeButton(android.R.string.cancel, null).show()
        }.summary = items.getOrNull(selected)
    }
}

internal fun PreferenceScreen.action(label: Int, click: (Preference) -> Unit): Preference =
    Preference(context).also { row ->
        row.setTitle(label)
        row.isIconSpaceReserved = false
        row.isPersistent = false
        row.setOnPreferenceClickListener { click(it); true }
        addPreference(row)
    }
