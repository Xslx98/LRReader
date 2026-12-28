package com.lanraragi.reader.ui.fragment

import android.os.Bundle
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.preference.Preference
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.dao.DirectionRule
import com.lanraragi.reader.domain.Category
import com.lanraragi.reader.server.ServerConnections
import com.lanraragi.reader.ui.SettingsActivity
import com.lanraragi.reader.util.suspendRunCatching
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

class DirectionRulesFragment : BasePreferenceFragmentCompat() {
    private val owner by lazy { ServerConnections.active() }
    private val index get() = ServiceRegistry.dataModule.readingDirections?.rules
    private var categories = emptyList<Category>()
    private var refresh: Job? = null
    private var dialog: AlertDialog? = null
        set(value) {
            field?.dismiss()
            field = value
        }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
    }

    override fun onResume() {
        super.onResume()
        (activity as SettingsActivity).setSettingsTitle(R.string.direction_rules)
        render()
    }

    override fun onDestroyView() {
        dialog?.dismiss()
        dialog = null
        refresh?.cancel()
        super.onDestroyView()
    }

    private fun render() {
        val conn = owner ?: return
        val rules = index ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val rows = suspendRunCatching { rules.list(conn.profileId) }.getOrElse { failed(); return@launch }
            val screen = preferenceManager.createPreferenceScreen(requireContext())
            screen.action(R.string.direction_tag) { tag() }.summary = conn.baseUrl
            screen.action(R.string.direction_category) { sync(it, true) }
            screen.action(R.string.refresh) { sync(it, false) }
            for (row in rows) {
                val name = categories.find { it.id == row.label }?.name ?: rules.name(conn.profileId, row.label) ?: row.label
                val size = if (row.category) rules.size(conn.profileId, row.label) else null
                val item = screen.action(if (row.category) R.string.direction_category else R.string.direction_tag) {
                    choose(row.category, row.label, row)
                }
                item.summary = listOfNotNull(if (row.category) name else row.label,
                    getString(if (row.kind == 2) R.string.direction_strip else R.string.direction_ordinary),
                    if (row.category) size?.toString() ?: "—" else null).joinToString(" · ")
            }
            preferenceScreen = screen
        }
    }

    private fun sync(item: Preference, select: Boolean) {
        val conn = owner ?: return
        if (refresh?.isActive == true) {
            refresh?.cancel()
            return
        }
        refresh = viewLifecycleOwner.lifecycleScope.launch {
            val title = item.title
            item.setTitle(android.R.string.cancel)
            try {
                categories = suspendRunCatching { requireNotNull(index).refresh(conn, !select) }
                    .getOrElse { failed(R.string.download_state_failed); return@launch }
                render()
                if (select) {
                    val labels = categories.map { it.name ?: it.id.orEmpty() }.toTypedArray()
                    dialog = AlertDialog.Builder(requireContext()).setTitle(R.string.direction_category)
                        .setItems(labels) { _, i -> categories[i].id?.let { choose(true, it, null) } }.show()
                }
            } finally {
                item.title = title
            }
        }
    }

    private fun tag() {
        val input = EditText(requireContext()).apply { setSingleLine() }
        dialog = AlertDialog.Builder(requireContext()).setTitle(R.string.direction_tag).setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ -> choose(false, input.text.toString(), null) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun choose(category: Boolean, label: String, previous: DirectionRule?) {
        val conn = owner ?: return
        val options = mutableListOf(getString(R.string.direction_ordinary), getString(R.string.direction_strip))
        if (previous != null) options.add(getString(R.string.lrr_category_action_delete))
        dialog = AlertDialog.Builder(requireContext()).setTitle(label)
            .setItems(options.toTypedArray()) { _, i ->
                refresh?.cancel()
                refresh = viewLifecycleOwner.lifecycleScope.launch {
                    suspendRunCatching {
                        check(conn == ServerConnections.active())
                        val rules = requireNotNull(index)
                        rules.edit(conn.profileId, category, label, (i + 1).takeIf { it <= 2 }, previous?.edited)
                    }.getOrElse { failed(); return@launch }
                    render()
                    if (category && i != 2) {
                        suspendRunCatching { index?.refresh(conn, true) }
                            .onFailure { failed(R.string.download_state_failed) }
                        render()
                    }
                }
            }.show()
    }

    private fun failed(message: Int = R.string.direction_invalid) = Toast.makeText(requireContext(), message, Toast.LENGTH_SHORT).show()
}
