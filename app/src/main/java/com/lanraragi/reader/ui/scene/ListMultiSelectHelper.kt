package com.lanraragi.reader.ui.scene

import android.view.View
import com.lanraragi.reader.ui.list.SelectionModel
import com.lanraragi.reader.ui.list.SelectionState
import com.lanraragi.reader.widget.list.EasyRecyclerView

/**
 * Multi-select on a list scene (gallery list, history), driven by the
 * screen's [SelectionModel]: a long press flips the pressed row (entering
 * the mode with it) and drags on from there, in or out of the mode; clicks
 * toggle rows while it is on, and the view only draws the model
 * ([EasyRecyclerView.checkedProvider]). Rows are named by [keyAt], so a list
 * that changes under the selection keeps every check on its own row.
 *
 * The model outlives the view (it lives in the ViewModel); a helper bound to
 * a model that is already selecting (a rotation, a process-death restore)
 * brings the mode chrome back at once.
 */
class ListMultiSelectHelper(
    private val model: SelectionModel,
    private val recyclerView: () -> EasyRecyclerView?,
    /** The key of the row at an adapter position, or null past the end. */
    private val keyAt: (position: Int) -> String?,
    /** The keys "select all" picks: every selectable row of the list. */
    private val selectableKeys: () -> List<String>,
    private val onModeChanged: (active: Boolean) -> Unit,
    private val onCheckedChanged: (checkedCount: Int) -> Unit,
) {

    private var dragSelect: DragSelectTouchListener? = null

    /** The mode the chrome was last told about. */
    private var shownActive = false

    val isActive: Boolean get() = model.isActive

    /** The selected row keys, in the order they were picked. */
    val checkedKeys: Set<String> get() = model.checked

    /**
     * Binds the model to [rv]: rows draw from it, and its changes reach the
     * chrome. Call once per list view; a selection already on shows at once.
     */
    fun attach(rv: EasyRecyclerView) {
        rv.checkedProvider = { position -> keyAt(position)?.let(model::isSelected) == true }
        model.onChanged = ::render
        render(model.state)
    }

    /** Stops drawing and reporting; the selection itself stays in the model. */
    fun detach() {
        // Unhook first: ending a drag may end the mode, which the old view must not draw.
        model.onChanged = null
        dragSelect?.cancel()
        recyclerView()?.checkedProvider = null
    }

    /**
     * Enables drag-to-select on [rv] (spec 2026-09-22-drag-select,
     * 2026-12-03-drag-select-in-mode): a long press keeps sliding to paint
     * the rows it passes. [canSelect] rows the drag passes over but never
     * checks; edge auto-scroll starts above [bottomOverlay] (the batch bar).
     */
    fun attachDragSelect(rv: EasyRecyclerView, bottomOverlay: View? = null, canSelect: (Int) -> Boolean) {
        val listener = DragSelectTouchListener(rv, model, keyAt, canSelect, bottomOverlay)
        rv.addOnItemTouchListener(listener)
        dragSelect = listener
    }

    /**
     * Long-press entry point, in or out of the mode: flips the pressed row
     * (entering the mode with it) and, the finger still down, drags on from
     * it. Returns true when the gesture was handled.
     */
    fun enterAndCheck(position: Int): Boolean {
        dragSelect?.let { return it.startDrag(position) }
        val key = keyAt(position) ?: return false
        model.toggle(key)
        return true
    }

    /**
     * Click entry point: toggles the clicked row while the mode is active.
     * Returns false (click not consumed) when the mode is inactive.
     */
    fun toggleChecked(position: Int): Boolean {
        if (!model.isActive) return false
        keyAt(position)?.let(model::toggle)
        return true
    }

    /** Unchecks [key] if it is selected (its row left the list). */
    fun forget(key: String) = model.setSelected(key, false)

    /** Drops the selected keys the list no longer holds. */
    fun retainAll(keys: Collection<String>) = model.retainAll(keys)

    fun exit() {
        dragSelect?.cancel()
        model.exit()
    }

    fun checkAll() = model.selectAll(selectableKeys())

    private fun render(state: SelectionState) {
        val active = state is SelectionState.Selecting
        if (active != shownActive) {
            shownActive = active
            if (!active) dragSelect?.cancel()
            onModeChanged(active)
        }
        if (state is SelectionState.Selecting) onCheckedChanged(state.checked.size)
        recyclerView()?.refreshChecked()
    }
}
