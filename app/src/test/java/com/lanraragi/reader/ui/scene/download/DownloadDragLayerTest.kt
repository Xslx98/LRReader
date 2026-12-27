package com.lanraragi.reader.ui.scene.download.part

import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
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
    private class Row(view: View) : RecyclerView.ViewHolder(view)

    @Test
    fun scrolledHolderIsRestoredOnFinishCancelAndRecycle() {
        val context = RuntimeEnvironment.getApplication()
        val recycler = RecyclerView(context)
        recycler.layoutManager = LinearLayoutManager(context)
        recycler.adapter = object : RecyclerView.Adapter<Row>() {
            override fun getItemCount() = 100
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
                Row(View(context).apply { layoutParams = RecyclerView.LayoutParams(200, 100) })
            override fun onBindViewHolder(holder: Row, position: Int) = Unit
        }
        recycler.scrollToPosition(50)
        val exact = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY)
        recycler.measure(exact, exact)
        recycler.layout(0, 0, 400, 400)
        assertNull(recycler.getChildAt(50))
        val target = checkNotNull(recycler.findViewHolderForAdapterPosition(50)).itemView
        val layer = DownloadDragLayer()
        layer.start(recycler, 50) { false }
        assertEquals(View.LAYER_TYPE_NONE, target.layerType)
        layer.start(recycler, 50) { true }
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
