/*
 * Copyright 2016 Hippo Seven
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
package com.lanraragi.reader.ui.scene.download

import android.content.Context
import android.content.DialogInterface
import android.view.LayoutInflater
import android.widget.LinearLayout
import androidx.appcompat.app.AlertDialog
import com.lanraragi.reader.R
import com.lanraragi.reader.widget.SearchBar
import androidx.core.content.ContextCompat
import com.lanraragi.framework.widget.SearchBarMover

/**
 * Manages the search dialog and search mode state for DownloadsScene.
 * Extracted from DownloadsScene (W11-3).
 */
internal class DownloadSearchHelper(private val callback: Callback) {

    interface Callback {
        val ehContext: Context?
        val viewModel: DownloadsViewModel
        fun updateForLabel()
        fun updateView()
        /** The SearchBar.Helper + SearchBarMover.Helper delegate (the Scene itself). */
        val searchBarHelper: SearchBar.Helper
        /** Told when the dialog's bar opens its suggestion list (the scene warms the tag cache). */
        val searchBarStateListener: SearchBar.OnStateChangeListener
        val searchBarMoverHelper: SearchBarMover.Helper
    }

    var searchDialog: AlertDialog? = null
        private set
    var searchBar: SearchBar? = null
        private set
    var searchBarMover: SearchBarMover? = null
        private set
    /** The dialog's search bar shows its suggestion list (dialog chrome only). */
    private var searchMode: Boolean = false

    private val searchKey: String? get() = callback.viewModel.filter.value.query

    fun gotoSearch(context: Context) {
        searchDialog?.let { it.show(); return }
        val layoutInflater = LayoutInflater.from(context)

        val drawable = ContextCompat.getDrawable(context, R.drawable.big_download)

        val linearLayout = layoutInflater.inflate(R.layout.download_search_dialog, null) as LinearLayout
        val bar = linearLayout.findViewById<SearchBar>(R.id.download_search_bar)
        searchBar = bar
        bar.setHelper(callback.searchBarHelper)
        bar.setOnStateChangeListener(callback.searchBarStateListener)
        bar.setIsComeFromDownload(true)
        bar.setEditTextHint(R.string.download_search_hint)
        bar.setLeftDrawable(drawable)
        bar.setLeftIconDecorative()
        bar.setText(searchKey)
        if (!searchKey.isNullOrEmpty()) {
            bar.setTitle(searchKey)
            bar.cursorToEnd()
        } else {
            bar.setTitleHint(R.string.download_search_hint)
        }

        bar.setRightDrawable(ContextCompat.getDrawable(context, R.drawable.v_magnify_x24))
        searchBarMover = SearchBarMover(callback.searchBarMoverHelper, bar)
        searchDialog = AlertDialog.Builder(context)
            .setMessage(R.string.download_search_gallery)
            .setView(linearLayout)
            .setCancelable(true)
            .setOnDismissListener { onSearchDialogDismiss(it) }
            .setNegativeButton(android.R.string.cancel) { dialog, _ ->
                bar.setText(null)
                bar.setTitle(null as String?)
                bar.applySearch(true)
                dialog.dismiss()
            }
            .setPositiveButton(android.R.string.ok) { dialog, _ ->
                bar.applySearch(true)
                dialog.dismiss()
            }.show()
    }

    private fun onSearchDialogDismiss(@Suppress("UNUSED_PARAMETER") dialog: DialogInterface) {
        searchMode = false
    }

    fun enterSearchMode(animation: Boolean) {
        val bar = searchBar ?: return
        val mover = searchBarMover ?: return
        if (searchMode) return
        searchMode = true
        bar.setState(SearchBar.STATE_SEARCH_LIST, animation)
        mover.returnSearchBarPosition(animation)
    }

    /** Searches the current label for [query] (the dialog's, or the one kept across a label switch). */
    fun startSearching(query: String? = searchKey) {
        if (searchMode) {
            searchMode = false
            searchBar?.setTitle(query)
            searchBar?.setState(SearchBar.STATE_NORMAL)
        }

        searchDialog?.dismiss()

        callback.updateForLabel()

        callback.viewModel.search(query)
    }

    fun onApplySearch(query: String) {
        searchBar?.hideKeyBoard()
        startSearching(query)
    }

    fun onSearchEditTextBackPressed() {
        if (searchMode) {
            searchMode = false
        }
        searchBar?.setState(SearchBar.STATE_NORMAL, true)
    }
}
