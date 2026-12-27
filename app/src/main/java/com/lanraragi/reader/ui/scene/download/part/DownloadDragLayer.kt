package com.lanraragi.reader.ui.scene.download.part

import android.view.View
import androidx.recyclerview.widget.RecyclerView
import com.lanraragi.reader.client.api.isTankoubonId
import com.lanraragi.reader.dao.DownloadInfo
import com.lanraragi.reader.ui.scene.download.boundRow

internal fun List<DownloadInfo>?.canDragRow(index: Int, boundId: String?): Boolean {
    val row = this?.boundRow(index, boundId) ?: return false
    return !isTankoubonId(row.arcid)
}

/** The drag manager is the only wrapper, so its positions are absolute adapter positions. */
internal class DownloadDragLayer {
    private var item: View? = null
    private var original = View.LAYER_TYPE_NONE

    fun start(recycler: RecyclerView?, position: Int, matches: (RecyclerView.ViewHolder) -> Boolean) {
        restore()
        val holder = recycler?.findViewHolderForAdapterPosition(position) ?: return
        if (holder.absoluteAdapterPosition != position || !matches(holder)) return
        item = holder.itemView
        original = holder.itemView.layerType
        holder.itemView.setLayerType(View.LAYER_TYPE_SOFTWARE, null)
    }

    fun restore(view: View? = item) {
        if (view == null || view !== item) return
        item = null
        view.setLayerType(original, null)
    }
}
