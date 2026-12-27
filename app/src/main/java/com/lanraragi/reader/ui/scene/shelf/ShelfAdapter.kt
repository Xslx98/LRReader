package com.lanraragi.reader.ui.scene.shelf

import android.text.format.DateUtils
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.view.isVisible
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.RecyclerView
import com.lanraragi.reader.R
import com.lanraragi.reader.cover.ArchiveCoverStamps
import com.lanraragi.reader.cover.LRRCacheKeyFactory
import com.lanraragi.reader.dao.ShelfBook
import com.lanraragi.reader.ui.list.ListDiffBinder
import com.lanraragi.reader.widget.LoadImageView

internal class ShelfAdapter(private val model: ShelfViewModel) : RecyclerView.Adapter<ShelfAdapter.Holder>() {
    val rows = ListDiffBinder<ShelfBook>(200) { old, new ->
        object : DiffUtil.Callback() {
            override fun getOldListSize() = old.size
            override fun getNewListSize() = new.size
            override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                old[oldItemPosition].book == new[newItemPosition].book
            override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int) =
                old[oldItemPosition] === new[newItemPosition]
        }
    }
    private var queue: String? = null
    private var local = emptySet<String>()
    private var grid = false

    init {
        rows.adapter = this
        stateRestorationPolicy = StateRestorationPolicy.PREVENT_WHEN_EMPTY
    }

    val drag = ItemTouchHelper(object : ItemTouchHelper.SimpleCallback(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) {
        private var changed: String? = null
        override fun isLongPressDragEnabled() = false
        override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) = Unit
        override fun onMove(rv: RecyclerView, src: RecyclerView.ViewHolder, target: RecyclerView.ViewHolder): Boolean {
            val id = queue ?: return false
            if (model.selection.isActive) return false
            rows.move(src.bindingAdapterPosition, target.bindingAdapterPosition)
            changed = id
            return true
        }
        override fun clearView(rv: RecyclerView, holder: RecyclerView.ViewHolder) {
            super.clearView(rv, holder)
            val id = changed ?: return
            changed = null
            if (id == queue) model.reorder(id, rows.items)
        }
    })

    fun show(page: ShelfViewModel.Page) {
        queue = page.queue
        grid = queue == null && model.grid
        local = page.rows.offline
        val books = if (queue == null) page.rows.filter(model.query, model.local) else page.rows.books
        rows.submit(books)
        model.selection.retainAll(books.map { it.book })
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val cover: LoadImageView = view.findViewById(R.id.thumb)
        val title: TextView = view.findViewById(R.id.title)
        val info: TextView = view.findViewById(R.id.posted)
        val progress: ProgressBar = view.findViewById(R.id.shelf_progress)
        val handle: View = view.findViewById(R.id.queue_drag)
    }

    override fun getItemCount() = rows.items.size
    override fun getItemViewType(position: Int) = if (grid) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context).inflate(R.layout.item_shelf, parent, false) as LinearLayout
        val holder = Holder(view)
        if (viewType == 1) {
            view.orientation = LinearLayout.VERTICAL
            holder.cover.layoutParams.apply { width = ViewGroup.LayoutParams.MATCH_PARENT; height *= 2 }
            view.getChildAt(1).layoutParams.width = ViewGroup.LayoutParams.MATCH_PARENT
        }
        holder.handle.setOnTouchListener { handle, event ->
            if (model.selection.isActive) return@setOnTouchListener false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> drag.startDrag(holder)
                MotionEvent.ACTION_UP -> handle.performClick()
            }
            true
        }
        holder.handle.setOnClickListener { move(holder) }
        return holder
    }

    private fun move(holder: Holder) {
        val id = queue ?: return
        val pos = holder.bindingAdapterPosition
        if (pos < 0) return
        val ctx = holder.itemView.context
        val input = android.widget.EditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_NUMBER
            setText(String.format(java.util.Locale.getDefault(), "%d", pos + 1))
            selectAll()
        }
        androidx.appcompat.app.AlertDialog.Builder(ctx).setTitle(R.string.lrr_sort_order_label).setView(input)
            .setPositiveButton(R.string.download_move_dialog_title) { _, _ ->
                val to = input.text.toString().toIntOrNull() ?: return@setPositiveButton
                if (id == queue && to in 1..rows.items.size) {
                    rows.move(pos, to - 1)
                    model.reorder(id, rows.items)
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val row = rows.items[position]
        val item = row.archive
        val ctx = holder.itemView.context
        holder.title.text = item.title
        holder.cover.load(LRRCacheKeyFactory.getThumbKey(row.book), ArchiveCoverStamps.bust(item.thumbnailUrl, row.book))
        holder.progress.max = item.pagecount
        holder.progress.progress = row.page + 1
        holder.progress.isVisible = item.pagecount > 0
        holder.handle.isVisible = queue != null
        holder.info.text = listOfNotNull(
            if (row.finished) ctx.getString(R.string.download_state_finish)
            else if (item.pagecount > 0) "${row.page + 1}/${item.pagecount}" else null,
            if (row.book in local) ctx.getString(R.string.download_state_downloaded) else null,
            if (row.activity > 0) DateUtils.getRelativeTimeSpanString(row.activity) else null,
        ).joinToString(" · ")
    }
}
