package com.lanraragi.reader.ui.scene.download.part

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.h6ah4i.android.widget.advrecyclerview.draggable.DraggableItemAdapter
import com.h6ah4i.android.widget.advrecyclerview.draggable.RecyclerViewDragDropManager
import com.h6ah4i.android.widget.advrecyclerview.utils.AbstractDraggableItemViewHolder
import com.lanraragi.reader.dao.DownloadInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class DownloadDragLayerTest {
    private class Row(view: View) : AbstractDraggableItemViewHolder(view)

    @Test
    fun scrolledHolderIsRestoredOnFinishCancelAndRecycle() {
        val context = RuntimeEnvironment.getApplication()
        val recycler = RecyclerView(context)
        recycler.layoutManager = LinearLayoutManager(context)
        val pageOffset = 100
        val rows = List(550) { i -> DownloadInfo().apply { arcid = "arc$i" } }
        rows[50].arcid = "TANK_1688000000"
        val adapter = object : RecyclerView.Adapter<Row>(), DraggableItemAdapter<Row> {
            override fun getItemId(position: Int) = position.toLong()
            override fun onCheckCanStartDrag(holder: Row, position: Int, x: Int, y: Int) = true
            override fun onGetItemDraggableRange(holder: Row, position: Int) = null
            override fun onMoveItem(fromPosition: Int, toPosition: Int) = Unit
            override fun onCheckCanDrop(draggingPosition: Int, dropPosition: Int) = true
            override fun onItemDragStarted(position: Int) = Unit
            override fun onItemDragFinished(fromPosition: Int, toPosition: Int, result: Boolean) = Unit
            override fun getItemCount() = 100
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                Row(View(context).apply { layoutParams = RecyclerView.LayoutParams(200, 100) })
            override fun onBindViewHolder(holder: Row, position: Int) = Unit
        }
        adapter.setHasStableIds(true)
        recycler.adapter = RecyclerViewDragDropManager().createWrappedAdapter(adapter)
        recycler.scrollToPosition(50)
        val exact = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        recycler.measure(exact, exact)
        recycler.layout(0, 0, 400, 400)
        assertNull(recycler.getChildAt(50))
        val target = checkNotNull(recycler.findViewHolderForAdapterPosition(50)).itemView
        val layer = DownloadDragLayer()
        layer.start(recycler, 50) { rows.canDragRow(it.absoluteAdapterPosition, rows[50].arcid) }
        assertEquals(View.LAYER_TYPE_NONE, target.layerType)
        layer.start(recycler, 50) { rows.canDragRow(pageOffset + it.absoluteAdapterPosition, rows[50].arcid) }
        assertEquals(View.LAYER_TYPE_NONE, target.layerType)
        layer.start(recycler, 50) { rows.canDragRow(pageOffset + it.absoluteAdapterPosition, "arc150") }
        layer.restore(View(context))
        assertEquals(View.LAYER_TYPE_SOFTWARE, target.layerType)
        layer.restore()
        assertEquals(View.LAYER_TYPE_NONE, target.layerType)
        target.setLayerType(View.LAYER_TYPE_HARDWARE, null)
        layer.start(recycler, 50) { true }
        layer.restore(target)
        assertEquals(View.LAYER_TYPE_HARDWARE, target.layerType)
        target.setLayerType(View.LAYER_TYPE_NONE, null)
        layer.restore()
        assertEquals(View.LAYER_TYPE_NONE, target.layerType)
        layer.start(recycler, 50) { true }
        layer.start(recycler, 5) { error("offscreen") }
        assertEquals(View.LAYER_TYPE_NONE, target.layerType)
    }
}
