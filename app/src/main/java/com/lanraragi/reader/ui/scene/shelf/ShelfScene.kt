package com.lanraragi.reader.ui.scene.shelf

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.RadioGroup
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.isVisible
import androidx.core.widget.doAfterTextChanged
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.GridLayoutManager
import com.lanraragi.framework.util.attrColor
import com.lanraragi.framework.util.isLightTheme
import com.lanraragi.reader.R
import com.lanraragi.reader.dao.ShelfStore
import com.lanraragi.reader.dao.queueIds
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.ui.collectFlow
import com.lanraragi.reader.ui.reader.ShelfReader
import com.lanraragi.reader.ui.scene.BatchBarAnimator
import com.lanraragi.reader.ui.scene.ListMultiSelectHelper
import com.lanraragi.reader.ui.scene.ToolbarScene
import com.lanraragi.reader.widget.Ripples
import com.lanraragi.reader.widget.list.EasyRecyclerView
import com.lanraragi.reader.widget.list.FastScroller
import com.lanraragi.reader.widget.list.HandlerDrawable

class ShelfScene : ToolbarScene() {
    private val model by lazy { ViewModelProvider(this)[ShelfViewModel::class.java] }
    private var selection: ListMultiSelectHelper? = null
    private var shelf: ShelfAdapter? = null
    private var reader: ShelfReader? = null
    private val page get() = model.page.value

    override fun getNavCheckedItem() = R.id.nav_shelf
    override fun onNavigationClick(view: View) = onBackPressed()
    override fun hasInSceneBack() = selection?.isActive == true
    override fun onBackPressed() {
        if (hasInSceneBack()) selection?.exit() else super.onBackPressed()
    }

    override fun onCreateView3(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        inflater.inflate(R.layout.scene_shelf, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        setTitle(R.string.shelf_title)
        setNavigationIcon(R.drawable.v_arrow_left_dark_x24)
        val list = view.findViewById<EasyRecyclerView>(R.id.recycler_view)
        val adapter = ShelfAdapter(model)
        shelf = adapter
        reader = ShelfReader(requireActivity(), viewLifecycleOwner, availability = model::availability)
        list.layoutManager = GridLayoutManager(view.context, 1)
        list.adapter = adapter
        list.selector = Ripples.rippleDrawable(!view.context.isLightTheme(), Color.TRANSPARENT.toDrawable())
        list.setDrawSelectorOnTop(true)
        adapter.drag.attachToRecyclerView(list)
        view.findViewById<FastScroller>(R.id.fast_scroller).apply {
            attachToRecyclerView(list)
            setHandlerDrawable(HandlerDrawable().apply { setColor(context.attrColor(R.attr.widgetColorThemeAccent)) })
        }
        bindSelection(view, list, adapter)
        controls(view)
        collectFlow(viewLifecycleOwner, model.page) { data ->
            if (data != null && model.owner == ServerSession.getActiveProfileId()) render(view, data)
        }
        collectFlow(viewLifecycleOwner, model.failed) { failed ->
            if (failed) Toast.makeText(view.context, R.string.download_state_failed, Toast.LENGTH_SHORT).show()
        }
    }

    override fun onResume() {
        super.onResume()
        if (model.owner <= 0 || model.owner != ServerSession.getActiveProfileId()) finish() else model.refresh()
    }

    override fun onDestroyView() {
        selection?.detach()
        selection = null
        shelf?.drag?.attachToRecyclerView(null)
        shelf = null
        reader = null
        setDrawersLocked(false)
        super.onDestroyView()
    }

    private fun controls(root: View) {
        root.findViewById<RadioGroup>(R.id.shelf_tabs).setOnCheckedChangeListener { _, id ->
            val queues = id == R.id.shelf_queues
            if (queues != (page?.queue != null)) model.select(if (queues) model.lastQueue else null)
        }
        root.findViewById<EditText>(R.id.shelf_search).apply {
            setText(model.query)
            doAfterTextChanged { model.query = it.toString(); filter(root) }
        }
        root.findViewById<CheckBox>(R.id.shelf_local).apply {
            isChecked = model.local
            setOnCheckedChangeListener { _, on -> model.local = on; filter(root) }
        }
        root.findViewById<CheckBox>(R.id.shelf_grid).setOnCheckedChangeListener { _, on ->
            if (model.grid != on) {
                model.grid = on
                model.refresh()
            }
        }
        root.findViewById<View>(R.id.queue_manage).setOnClickListener { manage() }
        root.findViewById<View>(R.id.queue_resume).setOnClickListener { resume(false) }
        root.findViewById<View>(R.id.queue_all).setOnClickListener {
            requestNotificationPermissionForDownloads()
            model.download()
        }
        collectFlow(viewLifecycleOwner, model.report) { text ->
            Toast.makeText(root.context, text, Toast.LENGTH_LONG).show()
        }
    }

    private fun render(root: View, data: ShelfViewModel.Page) {
        val queue = data.queue
        root.findViewById<RadioGroup>(R.id.shelf_tabs).check(if (queue == null) R.id.shelf_continue else R.id.shelf_queues)
        root.findViewById<View>(R.id.shelf_controls).isVisible = queue == null
        root.findViewById<View>(R.id.queue_controls).isVisible = queue != null
        root.findViewById<CheckBox>(R.id.shelf_grid).isChecked = model.grid
        val list = root.findViewById<EasyRecyclerView>(R.id.recycler_view)
        val columns = (resources.configuration.screenWidthDp / 160).coerceAtLeast(2)
        (list.layoutManager as GridLayoutManager).spanCount = if (model.grid && queue == null) columns else 1
        if (queue != null) {
            val ids = data.state.queueIds()
            val labels = ids.map { data.state.label(root.context, it) }
            root.findViewById<Spinner>(R.id.queue_selector).apply {
                onItemSelectedListener = null
                adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, labels)
                setSelection(ids.indexOf(queue), false)
                onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                    override fun onNothingSelected(parent: AdapterView<*>) = Unit
                    override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                        if (ids[pos] != queue) model.select(ids[pos])
                    }
                }
            }
        }
        filter(root)
    }

    private fun filter(root: View) {
        val current = page ?: return
        val adapter = shelf ?: return
        val list = root.findViewById<EasyRecyclerView>(R.id.recycler_view)
        val manager = list.layoutManager as GridLayoutManager
        val first = manager.findFirstVisibleItemPosition()
        val anchor = adapter.rows.items.getOrNull(first)?.book
        val top = manager.findViewByPosition(first)?.top ?: 0
        adapter.show(current)
        if (anchor != null && first > 0) {
            val pos = adapter.rows.items.indexOfFirst { it.book == anchor }
            if (pos >= 0) manager.scrollToPositionWithOffset(pos, top)
        }
        root.findViewById<View>(R.id.shelf_empty).isVisible = adapter.itemCount == 0
        val rows = current.rows
        root.findViewById<TextView>(R.id.shelf_summary).apply {
            isVisible = current.queue != null
            text = context.getString(R.string.queue_summary, rows.books.size, rows.done, rows.offline.size)
        }
        root.findViewById<View>(R.id.queue_resume).isEnabled = rows.books.size > rows.done
        root.findViewById<View>(R.id.queue_all).isEnabled = rows.books.isNotEmpty()
    }

    private fun bindSelection(root: View, list: EasyRecyclerView, adapter: ShelfAdapter) {
        val bar = root.findViewById<View>(R.id.batch_action_bar)
        val multi = ListMultiSelectHelper(
            model.selection, { list }, { adapter.rows.items.getOrNull(it)?.book },
            { adapter.rows.items.map { it.book } },
            { active ->
                setDrawersLocked(active)
                if (active) BatchBarAnimator.show(bar) else BatchBarAnimator.hide(bar)
                bar.findViewById<View>(R.id.batch_download).isVisible = page?.queue != null
                bar.findViewById<TextView>(R.id.batch_category).setText(
                    if (page?.queue == null) R.string.queue_add else R.string.queue_copy,
                )
            },
            { n -> bar.findViewById<TextView>(R.id.batch_count).text = resources.getQuantityString(R.plurals.batch_selected_count, n, n) },
        )
        selection = multi
        multi.attach(list)
        multi.attachDragSelect(list, bar) { true }
        list.setOnItemClickListener { _, _, pos, _ ->
            if (!multi.toggleChecked(pos)) adapter.rows.items.getOrNull(pos)?.let { reader?.open(it, page?.queue) }
            true
        }
        list.setOnItemLongClickListener { _, _, pos, _ -> multi.enterAndCheck(pos) }
        bar.findViewById<View>(R.id.batch_tankoubon).isVisible = false
        bar.findViewById<View>(R.id.batch_clear_new).isVisible = false
        bar.findViewById<View>(R.id.batch_select_all).setOnClickListener { multi.checkAll() }
        bar.findViewById<TextView>(R.id.batch_download).apply {
            setText(R.string.download_move_dialog_title)
            setOnClickListener { transfer(true) }
        }
        bar.findViewById<View>(R.id.batch_category).setOnClickListener { transfer(false) }
        bar.findViewById<TextView>(R.id.batch_delete).apply {
            setText(R.string.batch_remove_history)
            setOnClickListener { removeSelected() }
        }
    }

    private fun transfer(move: Boolean) {
        val current = page ?: return
        val checked = model.selection.checked
        val queue = current.queue
        val ctx = requireContext()
        if (queue == null) {
            val items = current.rows.books.filter { it.book in checked }.map { it.archive }
            QueuePicker(ctx, viewLifecycleOwner).add(items) { model.select(null) }
            return
        }
        val ids = current.state.queueIds() - queue
        val labels = ids.map { current.state.label(ctx, it) } + getString(R.string.queue_new)
        fun send(id: String?, name: String?) {
            model.transfer(queue, id, name, checked, move)
        }
        AlertDialog.Builder(ctx).setTitle(R.string.queue_title).setItems(labels.toTypedArray()) { _, i ->
            if (i < ids.size) send(ids[i], null) else queueName(ctx, "") { send(null, it) }
        }.show()
    }

    private fun removeSelected() {
        val current = page ?: return
        val checked = model.selection.checked
        val id = current.queue
        confirm(R.string.batch_remove_history, checked.size.toString()) {
            model.edit { if (id == null) dismiss(it, checked) else remove(it, id, checked) }
        }
    }

    private fun confirm(action: Int, label: String, apply: () -> Unit) {
        AlertDialog.Builder(requireContext()).setTitle(action).setMessage(label)
            .setPositiveButton(action) { _, _ -> apply() }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun resume(replay: Boolean) {
        val current = page ?: return
        val row = current.rows.resume(replay) ?: return
        reader?.open(row, current.queue, replay)
    }

    private fun manage() {
        val current = page ?: return
        val id = current.queue ?: return
        val ctx = requireContext()
        val actions = mutableListOf(R.string.queue_new)
        if (id != ShelfStore.LATER) actions.addAll(listOf(R.string.tank_rename, R.string.batch_delete))
        if (current.rows.books.isNotEmpty()) actions.addAll(listOf(R.string.queue_replay, R.string.clear_all))
        if (current.rows.done > 0) actions.add(R.string.queue_clear_done)
        if (current.rows.books.any { it.book in model.missing }) actions.add(R.string.queue_missing)
        val title = current.state.label(ctx, id)
        AlertDialog.Builder(ctx).setTitle(title).setItems(actions.map { getString(it) }.toTypedArray()) { _, i ->
            when (val action = actions[i]) {
                R.string.queue_new -> queueName(ctx, "") { name -> model.createQueue(name) }
                R.string.tank_rename -> queueName(ctx, title) { name -> model.edit { rename(it, id, name) } }
                R.string.queue_replay -> resume(true)
                else -> confirm(action, title) { model.clear(current, action) }
            }
        }.show()
    }
}
