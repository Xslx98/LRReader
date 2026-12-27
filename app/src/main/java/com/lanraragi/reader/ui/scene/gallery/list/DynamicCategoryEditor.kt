package com.lanraragi.reader.ui.scene.gallery.list

import android.view.View
import android.widget.CompoundButton
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.widget.doAfterTextChanged
import androidx.core.view.updateLayoutParams
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ViewModelProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.ui.collectFlow
import com.lanraragi.reader.ui.scene.BaseScene
import com.lanraragi.reader.ui.scene.LRRCategoriesViewModel
import com.lanraragi.reader.ui.scene.LRRCategoriesViewModel.CategoriesUiEvent

internal fun BaseScene.categoryEditor() = ViewModelProvider(this)[LRRCategoriesViewModel::class.java]

internal fun BaseScene.bindCategoryEditor() {
    val model = categoryEditor()
    var dialog: AlertDialog? = null
    viewLifecycleOwner.lifecycle.addObserver(object : DefaultLifecycleObserver {
        override fun onDestroy(owner: LifecycleOwner) {
            dialog?.dismiss()
        }
    })
    collectFlow(viewLifecycleOwner, model.editing) { draft ->
        dialog?.dismiss()
        dialog = draft?.let { showCategoryEditor(model, it) }
    }
    collectFlow(viewLifecycleOwner, model.uiEvent) { event ->
        val message = when (event) {
            is CategoriesUiEvent.ShowSuccess -> getString(event.messageResId)
            is CategoriesUiEvent.ShowError -> event.message
        }
        Toast.makeText(requireContext(), message, Toast.LENGTH_LONG).show()
    }
}

private fun BaseScene.showCategoryEditor(
    model: LRRCategoriesViewModel, draft: LRRCategoriesViewModel.Draft,
): AlertDialog {
    val scroll = ScrollView(requireContext())
    val form = layoutInflater.inflate(R.layout.dialog_category_edit, scroll, false)
    scroll.addView(form)
    form.findViewById<View>(R.id.category_type).visibility = View.GONE
    form.findViewById<View>(R.id.search_layout).visibility = View.VISIBLE
    val name = form.findViewById<EditText>(R.id.category_name)
    val search = form.findViewById<EditText>(R.id.category_search)
    name.setText(draft.name)
    search.setText(draft.filter)
    name.doAfterTextChanged { draft.name = it.toString() }
    search.doAfterTextChanged { draft.filter = it.toString() }
    form.findViewById<CompoundButton>(R.id.category_pinned).apply {
        isChecked = draft.pinned
        setOnCheckedChangeListener { _, checked -> draft.pinned = checked }
    }
    val dialog = AlertDialog.Builder(requireContext())
        .setTitle(getString(R.string.dynamic_save) + " · " + draft.server)
        .setMessage(R.string.dynamic_omitted)
        .setView(scroll)
        .setNegativeButton(android.R.string.cancel) { _, _ -> model.editing.value = null }
        .setOnCancelListener { model.editing.value = null }
        .setPositiveButton(android.R.string.ok, null)
        .show()
    dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        when {
            draft.name.isBlank() -> name.error = getString(R.string.lrr_category_name_empty)
            draft.filter.isBlank() -> search.error = getString(R.string.dynamic_required)
            else -> model.submit(draft)
        }
    }
    return dialog
}

internal fun GalleryListScene.renderSearchOverflow(chrome: SearchChrome) {
    val overflow = searchBar.findViewById<View>(R.id.search_overflow) ?: return
    val filter = GalleryListLoader.searchInputsFor(mUrlBuilder).filter
    val show = !isTankMode && filter != null && chrome == SearchChrome.Normal
    overflow.visibility = if (show) View.VISIBLE else View.GONE
    val width = overflow.layoutParams.width
    searchBar.findViewById<View>(R.id.search_title).updateLayoutParams<android.view.ViewGroup.MarginLayoutParams> {
        marginEnd = if (show) 2 * width else width
    }
    overflow.setOnClickListener { anchor ->
        val menu = androidx.appcompat.widget.PopupMenu(anchor.context, anchor)
        menu.menu.add(R.string.dynamic_save).setOnMenuItemClickListener {
            categoryEditor().offer("", filter, searchLayout.sortBy)
            true
        }
        menu.show()
    }
}
