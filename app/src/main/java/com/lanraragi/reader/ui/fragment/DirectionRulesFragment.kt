package com.lanraragi.reader.ui.fragment

import android.os.Bundle
import android.widget.EditText
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.lanraragi.reader.ui.collectFlow
import androidx.lifecycle.ViewModelProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.dao.DirectionRule
import com.lanraragi.reader.ui.SettingsActivity

class DirectionRulesFragment : BasePreferenceFragmentCompat() {
    private var displayed: DirectionRulesViewModel.Screen? = null
    private lateinit var model: DirectionRulesViewModel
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
    }

    override fun onViewCreated(view: android.view.View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        if (!com.lanraragi.reader.reading.ReadingDirections.AVAILABLE) return
        model = ViewModelProvider(this)[DirectionRulesViewModel::class.java]
        collectFlow(viewLifecycleOwner, model.state, ::render)
    }

    override fun onDestroyView() {
        displayed = null
        dialog = null
        super.onDestroyView()
    }

    private fun render(state: DirectionRulesViewModel.Screen) {
        val last = displayed
        displayed = state
        val same = last?.let { it.owner == state.owner && it.rows === state.rows && it.busy == state.busy } == true
        if (same && state.error == null && state.picker == null) return
        val screen = preferenceManager.createPreferenceScreen(requireContext())
        val conn = state.owner
        if (conn == null) {
            dialog = null
            state.error?.let { Toast.makeText(requireContext(), it, Toast.LENGTH_SHORT).show() }
            preferenceScreen = screen
            return
        }
        screen.action(R.string.direction_tag) { tag() }.apply { summary = conn.baseUrl; isEnabled = !state.busy }
        screen.action(R.string.direction_category) { model.sync(true) }.isEnabled = !state.busy
        screen.action(if (state.busy) android.R.string.cancel else R.string.refresh) { model.sync(false) }
        rows(screen, state, conn.profileId)
        preferenceScreen = screen
        feedback(state)
    }

    private fun rows(screen: androidx.preference.PreferenceScreen, state: DirectionRulesViewModel.Screen, id: Long) {
        for (row in state.rows) {
            val name = if (row.category) model.label(id, row) else row.label
            val size = if (row.category) model.size(id, row) else null
            val item = screen.action(if (row.category) R.string.direction_category else R.string.direction_tag) {
                choose(row.category, row.label, row)
            }
            item.isEnabled = !state.busy
            item.summary = listOfNotNull(name, getString(if (row.kind == 2) R.string.direction_strip else R.string.direction_ordinary),
                if (row.category) size?.toString() ?: "—" else null).joinToString(" · ")
        }
    }

    private fun feedback(state: DirectionRulesViewModel.Screen) {
        state.error?.let { Toast.makeText(requireContext(), it, Toast.LENGTH_SHORT).show(); model.consumed() }
        state.picker?.let { categories ->
            val labels = categories.map { it.name ?: it.id.orEmpty() }.toTypedArray()
            dialog = AlertDialog.Builder(requireContext()).setTitle(R.string.direction_category)
                .setItems(labels) { _, i -> categories[i].id?.let { choose(true, it, null) } }.show()
            model.consumed()
        }
    }

    private fun tag() {
        val input = EditText(requireContext()).apply { setSingleLine() }
        dialog = AlertDialog.Builder(requireContext()).setTitle(R.string.direction_tag).setView(input)
            .setPositiveButton(android.R.string.ok) { _, _ -> choose(false, input.text.toString(), null) }
            .setNegativeButton(android.R.string.cancel, null).show()
    }

    private fun choose(category: Boolean, label: String, previous: DirectionRule?) {
        val conn = model.state.value.owner ?: return
        val options = mutableListOf(getString(R.string.direction_ordinary), getString(R.string.direction_strip))
        if (previous != null) options.add(getString(R.string.lrr_category_action_delete))
        dialog = AlertDialog.Builder(requireContext()).setTitle(label)
            .setItems(options.toTypedArray()) { _, i ->
                model.choose(conn, category, label, previous, (i + 1).takeIf { it <= 2 })
            }.show()
    }
}
