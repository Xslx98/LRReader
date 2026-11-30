/*
 * Copyright 2021 xiaojieonly
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.lanraragi.reader.ui.scene.gallery.list

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Resources
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.IntDef
import androidx.core.view.ViewCompat
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.StaggeredGridLayoutManager
import com.lanraragi.reader.widget.list.MarginItemDecoration
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.cover.ArchiveCoverStamps
import com.lanraragi.reader.cover.LRRCacheKeyFactory
import com.lanraragi.reader.download.DownloadManager

import com.lanraragi.reader.domain.Archive
import com.lanraragi.reader.reading.ReadingProgressReconciler
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.ui.scene.TransitionNameFactory
import com.lanraragi.framework.util.TraceSections
import com.lanraragi.framework.util.traceSection
import com.lanraragi.reader.widget.SimpleRatingView
import com.lanraragi.reader.widget.TileThumbNew
import com.lanraragi.framework.util.ViewUtils
import com.lanraragi.reader.widget.LoadImageViewNew
import com.lanraragi.framework.widget.recyclerview.AutoStaggeredGridLayoutManager
import com.lanraragi.reader.client.api.isTankoubonId

@SuppressLint("InflateParams")
abstract class GalleryAdapterNew(
    private val mInflater: LayoutInflater,
    private val mResources: Resources,
    private val mRecyclerView: RecyclerView,
    type: Int,
    private var mShowFavourite: Boolean
) : RecyclerView.Adapter<GalleryAdapterNew.GalleryHolder>() {

    @IntDef(TYPE_LIST, TYPE_GRID)
    @Retention(AnnotationRetention.SOURCE)
    annotation class Type

    private val mLayoutManager = AutoStaggeredGridLayoutManager(0, StaggeredGridLayoutManager.VERTICAL)
    private val mPaddingTopSB: Int = mResources.getDimensionPixelOffset(R.dimen.gallery_padding_top_search_bar)

    /** Room under the last row so the FAB menu never covers it (the list clips to its padding off). */
    private val mPaddingBottomFab: Int = mResources.getDimensionPixelOffset(R.dimen.gallery_padding_bottom_fab)
    private var mListDecoration: MarginItemDecoration? = null
    private var mGirdDecoration: MarginItemDecoration? = null

    // Measure-only calculator view, never attached to a hierarchy.
    private val mListThumbHeight: Int by lazy {
        val calculator = mInflater.inflate(R.layout.item_gallery_list_thumb_height, null)
        ViewUtils.measureView(calculator, 1024, ViewGroup.LayoutParams.WRAP_CONTENT)
        calculator.measuredHeight
    }
    private val mListThumbWidth: Int by lazy { mListThumbHeight * 2 / 3 }
    private var mType = TYPE_INVALID
    private var myOnThumbItemClickListener: OnThumbItemClickListener? = null

    private val mDownloadManager: DownloadManager

    init {
        mRecyclerView.adapter = this
        mRecyclerView.layoutManager = mLayoutManager
        mRecyclerView.setHasFixedSize(true)
        mRecyclerView.setItemViewCacheSize(20) // Cache more VHs for smoother scrolling

        setType(type)

        mDownloadManager = ServiceRegistry.dataModule.downloadManager
    }

    private fun adjustPadding() {
        mRecyclerView.setPadding(
            mRecyclerView.paddingLeft,
            mRecyclerView.paddingTop + mPaddingTopSB,
            mRecyclerView.paddingRight,
            mRecyclerView.paddingBottom + mPaddingBottomFab
        )
    }

    fun getType(): Int = mType

    @SuppressLint("NotifyDataSetChanged")
    fun setType(type: Int) {
        if (type == mType) {
            return
        }
        mType = type

        when (type) {
            TYPE_GRID -> {
                val columnWidth = mResources.getDimensionPixelOffset(AppearanceSettings.getThumbSizeResId())
                mLayoutManager.columnSize = columnWidth
                mLayoutManager.strategy = AutoStaggeredGridLayoutManager.STRATEGY_SUITABLE_SIZE
                mListDecoration?.let { mRecyclerView.removeItemDecoration(it) }
                if (mGirdDecoration == null) {
                    val interval = mResources.getDimensionPixelOffset(R.dimen.gallery_grid_interval)
                    val paddingH = mResources.getDimensionPixelOffset(R.dimen.gallery_grid_margin_h)
                    val paddingV = mResources.getDimensionPixelOffset(R.dimen.gallery_grid_margin_v)
                    mGirdDecoration = MarginItemDecoration(interval, paddingH, paddingV, paddingH, paddingV)
                }
                mRecyclerView.addItemDecoration(mGirdDecoration!!)
                mGirdDecoration!!.applyPaddings(mRecyclerView)
                adjustPadding()
                notifyDataSetChanged()
            }
            else -> {
                // TYPE_LIST or default
                val columnWidth = mResources.getDimensionPixelOffset(AppearanceSettings.getDetailSizeResId())
                mLayoutManager.columnSize = columnWidth
                mLayoutManager.strategy = AutoStaggeredGridLayoutManager.STRATEGY_MIN_SIZE
                mGirdDecoration?.let { mRecyclerView.removeItemDecoration(it) }
                if (mListDecoration == null) {
                    val interval = mResources.getDimensionPixelOffset(R.dimen.gallery_list_interval)
                    val paddingH = mResources.getDimensionPixelOffset(R.dimen.gallery_list_margin_h)
                    val paddingV = mResources.getDimensionPixelOffset(R.dimen.gallery_list_margin_v)
                    mListDecoration = MarginItemDecoration(interval, paddingH, paddingV, paddingH, paddingV)
                }
                mRecyclerView.addItemDecoration(mListDecoration!!)
                mListDecoration!!.applyPaddings(mRecyclerView)
                adjustPadding()
                notifyDataSetChanged()
            }
        }
    }

    /**
     * Re-read detail/thumb size from settings and update the layout manager column size.
     * Call this from onResume() to pick up changes made in settings without requiring a mode toggle.
     */
    fun refreshColumnSize() {
        val columnWidth = when (mType) {
            TYPE_GRID -> mResources.getDimensionPixelOffset(AppearanceSettings.getThumbSizeResId())
            else -> mResources.getDimensionPixelOffset(AppearanceSettings.getDetailSizeResId())
        }
        mLayoutManager.columnSize = columnWidth
        mRecyclerView.requestLayout()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): GalleryHolder {
        val layoutId = when (viewType) {
            TYPE_GRID -> R.layout.item_gallery_grid_new
            else -> R.layout.item_gallery_list_new
        }

        val holder = GalleryHolder(
            mInflater.inflate(layoutId, parent, false),
            myOnThumbItemClickListener,
            viewType
        )

        if (viewType == TYPE_LIST) {
            val lp = holder.thumb.layoutParams
            lp.width = mListThumbWidth
            lp.height = mListThumbHeight
            holder.thumb.layoutParams = lp
        }

        return holder
    }

    override fun getItemViewType(position: Int): Int = mType

    open fun getDataAt(position: Int): Archive? = null

    override fun onBindViewHolder(holder: GalleryHolder, position: Int, payloads: MutableList<Any>) {
        if (isPartialRebind(payloads)) {
            if (payloads.any { it === PAYLOAD_DOWNLOAD_BADGE }) bindDownloadBadge(holder, position)
            if (payloads.any { it === PAYLOAD_READ_PROGRESS }) getDataAt(position)?.let { bindPages(holder, it) }
        } else {
            super.onBindViewHolder(holder, position, payloads)
        }
    }

    /**
     * The "p/NP" label: the page the reader opens on, by the same reconcile
     * of the local save and the list's server snapshot that picks the
     * reader's start page ([ReadingProgressReconciler.resolveOffline], as
     * the detail header). The raw snapshot alone lagged behind every page
     * read since the list loaded. Grid rows carry no label.
     */
    private fun bindPages(holder: GalleryHolder, archive: Archive) {
        val pages = holder.pages ?: return
        val label = pagesLabel(pages.context, archive, AppearanceSettings.getShowGalleryPages())
        pages.text = label
        pages.visibility = if (label == null) View.GONE else View.VISIBLE
    }

    /**
     * Partial bind for [PAYLOAD_DOWNLOAD_BADGE]: flips only the "downloaded"
     * membership badge. Deliberately does NOT touch thumb.load() — a full
     * rebind cancels and restarts the row's in-flight thumbnail request,
     * which is the whole reason bulk download events use a payload.
     */
    private fun bindDownloadBadge(holder: GalleryHolder, position: Int) {
        if (mType == TYPE_GRID) return // grid rows carry no badge
        val archive = getDataAt(position) ?: return
        val arcid = archive.arcid
        holder.downloaded?.visibility =
            if (!isTankoubonId(arcid) && mDownloadManager.containDownloadInfo(arcid)) {
                View.VISIBLE
            } else {
                View.GONE
            }
    }

    override fun onBindViewHolder(holder: GalleryHolder, position: Int): Unit = traceSection(TraceSections.LIST_BIND) {
        val archive = getDataAt(position) ?: return
        val arcid = archive.arcid

        when (mType) {
            TYPE_GRID -> {
                (holder.thumb as TileThumbNew).setThumbSize(0, 0)
                holder.thumb.load(LRRCacheKeyFactory.getThumbKey(arcid), ArchiveCoverStamps.bust(archive.thumbnailUrl, arcid))
                holder.category?.visibility = View.GONE
                holder.simpleLanguage?.text = null
            }
            else -> {
                holder.thumb.load(LRRCacheKeyFactory.getThumbKey(arcid), ArchiveCoverStamps.bust(archive.thumbnailUrl, arcid))
                holder.title?.text = archive.title
                holder.uploader?.text = null
                if (!AppearanceSettings.getShowGalleryRating()) {
                    holder.rating?.visibility = View.INVISIBLE
                } else {
                    holder.rating?.setRating(archive.rating)
                }
                // The category label is unused on archive rows — repurposed as
                // the badge marking folded Tankoubon pseudo-entries.
                val isTank = isTankoubonId(arcid)
                if (isTank) {
                    holder.category?.setText(R.string.tank_badge)
                    holder.category?.visibility = View.VISIBLE
                } else {
                    holder.category?.visibility = View.GONE
                }
                holder.posted?.text = null
                bindPages(holder, archive)
                holder.simpleLanguage?.text = null
                holder.simpleLanguage?.visibility = View.GONE
                holder.favourite?.visibility = View.GONE
                holder.downloaded?.visibility =
                    if (!isTank && mDownloadManager.containDownloadInfo(arcid)) View.VISIBLE else View.GONE
            }
        }
        ViewCompat.setTransitionName(holder.thumb, TransitionNameFactory.getThumbTransitionName(arcid))
    }

    fun setThumbItemClickListener(listener: OnThumbItemClickListener?) {
        myOnThumbItemClickListener = listener
    }

    interface OnThumbItemClickListener {
        fun onThumbItemClick(position: Int, view: View, archive: Archive?)
    }

    inner class GalleryHolder(
        itemView: View,
        onThumbItemClickListener: OnThumbItemClickListener?,
        mType: Int
    ) : RecyclerView.ViewHolder(itemView) {

        @JvmField val thumb: LoadImageViewNew = itemView.findViewById(R.id.thumb_new)
        @JvmField var title: TextView? = itemView.findViewById(R.id.title)
        @JvmField val uploader: TextView? = itemView.findViewById(R.id.uploader)
        @JvmField val rating: SimpleRatingView? = itemView.findViewById(R.id.rating)
        @JvmField val category: TextView? = itemView.findViewById(R.id.category)
        @JvmField val posted: TextView? = itemView.findViewById(R.id.posted)
        @JvmField val pages: TextView? = itemView.findViewById(R.id.pages)
        @JvmField val simpleLanguage: TextView? = itemView.findViewById(R.id.simple_language)
        @JvmField val favourite: ImageView? = itemView.findViewById(R.id.favourited)
        @JvmField val downloaded: ImageView? = itemView.findViewById(R.id.downloaded)

        init {
            if (mType == 0) {
                thumb.setOnClickListener {
                    if (onThumbItemClickListener != null) {
                        val position = bindingAdapterPosition
                        // Guard NO_POSITION: a click landing mid-removal/animation
                        // would otherwise call getDataAt(-1).
                        if (position != RecyclerView.NO_POSITION) {
                            onThumbItemClickListener.onThumbItemClick(position, itemView, getDataAt(position))
                        }
                    }
                }
            }
        }
    }

    companion object {
        const val TYPE_INVALID = -1
        const val TYPE_LIST = 0
        const val TYPE_GRID = 1

        /** Change payload: refresh only the "downloaded" membership badge. */
        @JvmField
        val PAYLOAD_DOWNLOAD_BADGE = Any()

        /**
         * The "p/NP" label of [archive], or null when hidden: the setting is
         * off, the page count unknown, or the row a tank (its progress is
         * GLOBAL across members, so "p/NP" against one pagecount would lie).
         */
        fun pagesLabel(context: Context, archive: Archive, showPages: Boolean): String? {
            if (!showPages || archive.pagecount <= 0 || isTankoubonId(archive.arcid)) return null
            val page1 = ReadingProgressReconciler.resolveOffline(
                context, archive.arcid, archive.progress, archive.lastreadtime, archive.serverProfileId,
            ) + 1
            return "${page1.coerceIn(1, archive.pagecount)}/${archive.pagecount}P"
        }

        /** Change payload: refresh only the "p/NP" reading-progress label (the reader may have moved it). */
        @JvmField
        val PAYLOAD_READ_PROGRESS = Any()

        /**
         * True when a payload bind may take the partial path (badge and/or
         * pages label only, never the thumbnail). RecyclerView merges payload
         * lists across pending updates, so any unknown payload forces a full bind.
         */
        fun isPartialRebind(payloads: List<Any>): Boolean =
            payloads.isNotEmpty() && payloads.all { it === PAYLOAD_DOWNLOAD_BADGE || it === PAYLOAD_READ_PROGRESS }
    }
}
