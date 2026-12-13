/*
 * Copyright 2015 Hippo Seven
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

package com.lanraragi.reader.widget

import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.findViewTreeLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import com.lanraragi.reader.domain.splitNamespace
import android.animation.Animator
import android.animation.ObjectAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import androidx.core.graphics.withSave
import androidx.core.view.isVisible
import androidx.core.widget.TextViewCompat
import com.lanraragi.framework.util.attrColor
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.os.Parcelable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.FloatProperty
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.BaseAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import android.view.accessibility.AccessibilityManager
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.StringRes
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.widget.TooltipCompat
import androidx.core.content.ContextCompat
import com.google.android.material.card.MaterialCardView
import com.lanraragi.reader.R
import com.lanraragi.reader.tagtranslation.TagTranslationDatabase
import com.lanraragi.reader.tagtranslation.TagTranslationDatabase.Companion.NAMESPACE_TO_PREFIX
import com.lanraragi.reader.client.api.LRRTagCache
import com.lanraragi.reader.settings.AppearanceSettings
import kotlinx.coroutines.launch
import com.lanraragi.framework.util.AnimationUtils
import com.lanraragi.framework.util.MathUtils
import android.animation.AnimatorListenerAdapter
import com.lanraragi.framework.util.ViewUtils

class SearchBar : MaterialCardView,
    View.OnClickListener,
    TextView.OnEditorActionListener,
    TextWatcher,
    SearchEditText.SearchEditTextListener {

    constructor(context: Context) : super(context)
    constructor(context: Context, attrs: AttributeSet?) : super(context, attrs)
    constructor(context: Context, attrs: AttributeSet?, defStyleAttr: Int) : super(context, attrs, defStyleAttr)

    companion object {

        private const val STATE_KEY_SUPER = "super"
        private const val STATE_KEY_STATE = "state"

        private const val ANIMATE_TIME = 300L
        private const val LRR_SUGGEST_DEBOUNCE_MS = 150L

        /**
         * After the query goes from text to empty, the right icon waits this
         * long before it turns into "clear search history": a quick second
         * tap on the ✕ (clear the text, tap again) still lands on the
         * harmless ✕. Opening the bar on an empty query switches at once.
         */
        internal const val CLEAR_HISTORY_SWITCH_DELAY_MS = 300L

        const val STATE_NORMAL = 0
        const val STATE_SEARCH = 1
        const val STATE_SEARCH_LIST = 2

        /**
         * The keyword the translation dataset is searched with: the trailing
         * free words of [text], after the last `namespace:` / `$`-quoted
         * token. Null when there are none, or when the user turned dataset
         * suggestions off ([enabled]); server tags and history still show.
         */
        internal fun datasetKeyword(text: String, enabled: Boolean): String? {
            if (!enabled) return null
            val words = text.split(" ").dropLastWhile { it.isEmpty() }
            val free = words.takeLastWhile { !it.contains(":") && !it.contains("$") }
            return free.joinToString(" ").trim().ifEmpty { null }
        }

        /** Max history rows shown in the suggestion list (triage decision, issue #12). */
        private const val HISTORY_SUGGESTION_LIMIT = 10

        // Typed animator property: a "progress" string made ObjectAnimator find
        // setProgress by reflection, which only worked because R8 happens to keep
        // View setters (audit 2026-10-06e STAB-02).
        private val PROGRESS = object : FloatProperty<SearchBar>("progress") {
            override fun setValue(bar: SearchBar, value: Float) = bar.setBarProgress(value)

            override fun get(bar: SearchBar): Float = bar.getBarProgress()
        }
    }

    private var mState = STATE_NORMAL

    private val mRect = Rect()
    private var mWidth = 0
    private var mHeight = 0
    private var mBaseHeight = 0
    private var mProgress = 0f

    private var mMenuButton: ImageView
    private var mTitleTextView: TextView
    /** The title's own colours (primary text), restored after [setTitleHint]. */
    private var titleTextColors: ColorStateList
    private var mActionButton: ImageView
    private var mEditText: SearchEditText
    private var mListView: ListView
    private var mListContainer: View
    private var mListHeader: View

    private var mViewTransition: ViewTransition

    private var mSuggestionList: MutableList<Suggestion>
    private var mSuggestionAdapter: SuggestionAdapter

    private var mHelper: Helper? = null
    private var mOnStateChangeListener: OnStateChangeListener? = null
    private var mSuggestionProvider: SuggestionProvider? = null
    private var mHistoryStore: HistoryStore? = null

    private var mAllowEmptySearch = true

    private var mInAnimation = false

    private var showTranslation: Boolean

    private var isComeFromDownload = false

    init {
        showTranslation = AppearanceSettings.getShowTagTranslations()

        val inflater = LayoutInflater.from(context)
        inflater.inflate(R.layout.widget_search_bar, this)
        mMenuButton = ViewUtils.requireView(this, R.id.search_menu) as ImageView
        mTitleTextView = ViewUtils.requireView(this, R.id.search_title) as TextView
        mActionButton = ViewUtils.requireView(this, R.id.search_action) as ImageView
        mEditText = ViewUtils.requireView(this, R.id.search_edit_text) as SearchEditText
        mListContainer = ViewUtils.requireView(this, R.id.list_container)
        mListView = ViewUtils.requireView(mListContainer, R.id.search_bar_list) as ListView
        mListHeader = ViewUtils.requireView(mListContainer, R.id.list_header)

        // Title and edit field share size and paddings, so tapping the bar
        // swaps them without the text moving.
        titleTextColors = mTitleTextView.textColors
        OpticalTextCentering.apply(mTitleTextView)
        OpticalTextCentering.apply(mEditText)

        mViewTransition = ViewTransition(mTitleTextView, mEditText)

        mTitleTextView.setOnClickListener(this)
        mMenuButton.setOnClickListener(this)
        mActionButton.setOnClickListener(this)
        mEditText.setSearchEditTextListener(this)
        mEditText.setOnEditorActionListener(this)
        mEditText.addTextChangedListener(this)

        // Get base height
        ViewUtils.measureView(this, ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        mBaseHeight = measuredHeight

        mSuggestionList = ArrayList()
        mSuggestionAdapter = SuggestionAdapter(LayoutInflater.from(getContext()))
        mListView.adapter = mSuggestionAdapter
        mListView.setOnItemClickListener { _, _, position, _ ->
            mSuggestionList[position].onClick()
        }
        mListView.setOnItemLongClickListener { _, _, position, _ ->
            mSuggestionList[position].onLongClick()
            true
        }
    }

    private fun addListHeader() {
        mListHeader.visibility = VISIBLE
    }

    private fun removeListHeader() {
        mListHeader.visibility = GONE
    }

    private var lrrSuggestJob: Job? = null

    // Right-icon "clear search history" mode. While it is on, the bar owns the
    // action button's icon, description and click; what the scene showed, and
    // anything it sets in the meantime, is put back when the mode ends.
    private var sceneRightDrawable: Drawable? = null
    private var sceneRightDescription: CharSequence? = null
    private var clearHistoryMode = false
    private var clearHistoryPending = false
    private var lastQueryEmpty = true
    private var clearHistoryDialog: AlertDialog? = null
    private val clearHistoryIcon: Drawable? by lazy {
        ContextCompat.getDrawable(context, R.drawable.v_history_delete_x24)?.mutate()?.also {
            it.setTint(context.attrColor(R.attr.drawableColorPrimary))
        }
    }
    private val enterClearHistoryMode = Runnable {
        clearHistoryPending = false
        updateRightAction()
    }

    /**
     * Tag suggestions — the translation dataset ([translationKeyword], when
     * set) first, then the server's tags — are linear scans over tens of
     * thousands of entries, so they run debounced on [Dispatchers.Default]
     * and are appended when ready (audit C36).
     */
    private fun scheduleTagSuggestions(text: String, translationKeyword: String?) {
        lrrSuggestJob?.cancel()
        if (text.isEmpty()) return
        // The view tree's lifecycle scope: the work ends with the screen.
        val scope = findViewTreeLifecycleOwner()?.lifecycleScope ?: return
        val translationDb = if (translationKeyword != null) TagTranslationDatabase.getInstance(context) else null
        lrrSuggestJob = scope.launch {
            delay(LRR_SUGGEST_DEBOUNCE_MS)
            val (hints, tags) = withContext(Dispatchers.Default) {
                val hints = if (translationDb != null && translationKeyword != null) {
                    translationDb.suggest(translationKeyword)
                } else {
                    emptyList()
                }
                hints to LRRTagCache.suggest(text)
            }
            run {
                // Typed on meanwhile: a newer run owns the list.
                if (mEditText.text?.toString() != text) return@run
                var added = false
                // Track keywords already added to avoid duplicates between local and server tags
                val exclude = HashSet<String>()
                for (hint in hints) {
                    exclude.add(hint.second.lowercase())
                    mSuggestionList.add(TagSuggestion(if (showTranslation) hint.first else null, hint.second))
                    added = true
                }
                for (tag in tags) {
                    val ns = tag.namespace
                    val fullTag = if (ns.isNullOrEmpty()) tag.text else "$ns:${tag.text}"
                    if (fullTag.lowercase() !in exclude) {
                        mSuggestionList.add(TagSuggestion(null, fullTag))
                        added = true
                    }
                }
                if (added) {
                    addListHeader()
                    @Suppress("NotifyDataSetChanged")
                    mSuggestionAdapter.notifyDataSetChanged()
                }
            }
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        // A switch still pending at the last detach was dropped there.
        updateRightAction()
    }

    override fun onDetachedFromWindow() {
        lrrSuggestJob?.cancel()
        removeCallbacks(enterClearHistoryMode)
        clearHistoryPending = false
        // An OK after the screen is gone would clear only the snapshot: the
        // store's scope ends with the view.
        clearHistoryDialog?.dismiss()
        clearHistoryDialog = null
        super.onDetachedFromWindow()
    }

    /**
     * Rebuilds the suggestion list in place, without scrolling it: the host
     * calls this once it has warmed the tag cache (the bar fetches nothing).
     */
    fun refreshSuggestions() {
        updateSuggestions(scrollToTop = false)
    }

    private fun updateSuggestions(scrollToTop: Boolean = true) {
        mSuggestionList.clear()
        val editable = mEditText.text
        var text = ""
        if (editable != null) {
            text = editable.toString()
        }

        if (mSuggestionProvider != null) {
            val suggestions = mSuggestionProvider!!.providerSuggestions(text)
            if (suggestions != null && suggestions.isNotEmpty()) {
                mSuggestionList.addAll(suggestions)
            }
        }

        // Per-profile search history via the injected store (scenes that don't
        // set one — e.g. the downloads filter — simply show no history rows).
        mHistoryStore?.let { store ->
            val keywords = if (text.isEmpty()) {
                store.recent(HISTORY_SUGGESTION_LIMIT)
            } else {
                store.matching(text, HISTORY_SUGGESTION_LIMIT)
            }
            for (keyword in keywords) {
                mSuggestionList.add(HistorySuggestion(keyword))
            }
        }

        val translationKeyword = datasetKeyword(text, AppearanceSettings.getDatasetSearchSuggestions())

        // Translation-dataset and server tag suggestions: off the main
        // thread, debounced, appended when ready.
        scheduleTagSuggestions(text, translationKeyword)

        if (mSuggestionList.isEmpty()) {
            removeListHeader()
        } else {
            addListHeader()
        }
        // BaseAdapter only supports notifyDataSetChanged() — no granular notifications
        @Suppress("NotifyDataSetChanged")
        mSuggestionAdapter.notifyDataSetChanged()

        if (scrollToTop) {
            mListView.setSelection(0)
        }
        updateRightAction()
    }

    /**
     * The right icon clears the search history while the recent-history list
     * is on screen: the list is showing, the query is empty and there is
     * history. Otherwise it is whatever the scene set (the ✕ clears the text).
     */
    private fun updateRightAction() {
        val store = mHistoryStore
        val empty = mEditText.text.isNullOrEmpty()
        val justEmptied = empty && !lastQueryEmpty
        lastQueryEmpty = empty
        val wanted = store != null && mState == STATE_SEARCH_LIST && empty &&
            store.recent(1).isNotEmpty()
        if (!wanted) {
            removeCallbacks(enterClearHistoryMode)
            clearHistoryPending = false
            setClearHistoryMode(false)
            return
        }
        if (clearHistoryMode || clearHistoryPending) return
        if (justEmptied) {
            clearHistoryPending = true
            postDelayed(enterClearHistoryMode, CLEAR_HISTORY_SWITCH_DELAY_MS)
        } else {
            setClearHistoryMode(true)
        }
    }

    private fun setClearHistoryMode(on: Boolean) {
        if (clearHistoryMode == on) return
        clearHistoryMode = on
        if (on) {
            // Outside the mode the button shows exactly what the scene set.
            sceneRightDrawable = mActionButton.drawable
            sceneRightDescription = mActionButton.contentDescription
            val label = context.getString(R.string.settings_privacy_clear_search_history)
            mActionButton.setImageDrawable(clearHistoryIcon)
            mActionButton.contentDescription = label
            TooltipCompat.setTooltipText(mActionButton, label)
        } else {
            mActionButton.setImageDrawable(sceneRightDrawable)
            mActionButton.contentDescription = sceneRightDescription
            TooltipCompat.setTooltipText(mActionButton, null)
        }
    }

    /** Same scope and wording as Settings > Privacy > Clear search history. */
    private fun confirmClearHistory() {
        if (clearHistoryDialog?.isShowing == true) return
        clearHistoryDialog = AlertDialog.Builder(context)
            .setTitle(R.string.settings_privacy_clear_search_history)
            .setMessage(R.string.clear_search_history_confirm)
            .setPositiveButton(android.R.string.ok) { _, _ ->
                mHistoryStore?.clear()
                updateSuggestions(false)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { clearHistoryDialog = null }
            .show()
    }

    fun setAllowEmptySearch(allowEmptySearch: Boolean) {
        mAllowEmptySearch = allowEmptySearch
    }

    val editTextTextSize: Float
        get() = mEditText.textSize

    fun setEditTextHint(hint: CharSequence?) {
        mEditText.hint = hint
    }

    fun setEditTextHint(resId: Int) {
        mEditText.setHint(resId)
    }

    fun setHelper(helper: Helper?) {
        mHelper = helper
    }

    fun setOnStateChangeListener(listener: OnStateChangeListener?) {
        mOnStateChangeListener = listener
    }

    fun setSuggestionProvider(suggestionProvider: SuggestionProvider?) {
        mSuggestionProvider = suggestionProvider
    }

    fun setHistoryStore(historyStore: HistoryStore?) {
        mHistoryStore = historyStore
        updateRightAction()
    }

    fun setText(text: String?) {
        mEditText.setText(text)
    }

    fun cursorToEnd() {
        val text = mEditText.text
        if (text != null) {
            mEditText.setSelection(mEditText.text!!.length)
        }
    }

    fun setTitle(title: String?) {
        mTitleTextView.setTextColor(titleTextColors)
        mTitleTextView.text = title
    }

    fun setTitle(resId: Int) {
        mTitleTextView.setTextColor(titleTextColors)
        mTitleTextView.setText(resId)
    }

    /**
     * Shows [resId] in the collapsed bar as a prompt, in the edit field's hint
     * colour: the title is primary text (it shows the query), so a prompt in
     * it would read as a query already entered. Any [setTitle] or [setSearch]
     * puts the primary colour back.
     */
    fun setTitleHint(resId: Int) {
        mTitleTextView.setTextColor(mEditText.hintTextColors)
        mTitleTextView.setText(resId)
    }

    fun setSearch(search: String?) {
        mTitleTextView.setTextColor(titleTextColors)
        mTitleTextView.text = search
        mEditText.setText(search)
    }

    fun setLeftDrawable(drawable: Drawable?) {
        if (drawable == null) {
            mMenuButton.visibility = GONE
        }
        mMenuButton.setImageDrawable(drawable)
    }

    fun setLeftDrawable(view: ImageView?) {
        if (view == null) {
            mMenuButton.visibility = GONE
        }
        if (view != null) {
            mMenuButton = view
        }
    }

    fun setRightDrawable(drawable: Drawable?) {
        if (clearHistoryMode) sceneRightDrawable = drawable else mActionButton.setImageDrawable(drawable)
    }

    fun setLeftIconContentDescription(@StringRes resId: Int) {
        mMenuButton.contentDescription = context.getString(resId)
    }

    fun setRightIconContentDescription(@StringRes resId: Int) {
        val description = context.getString(resId)
        if (clearHistoryMode) sceneRightDescription = description else mActionButton.contentDescription = description
    }

    fun setLeftIconDecorative() {
        mMenuButton.contentDescription = null
        mMenuButton.importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun setLeftIconVisibility(visibility: Int) {
        mMenuButton.visibility = visibility
    }

    fun setRightIconVisibility(visibility: Int) {
        mActionButton.visibility = visibility
    }

    fun setEditTextMargin(left: Int, right: Int) {
        val lp = mEditText.layoutParams as MarginLayoutParams
        lp.leftMargin = left
        lp.rightMargin = right
        mEditText.layoutParams = lp
    }

    fun setIsComeFromDownload(isComeFromDownload: Boolean) {
        this.isComeFromDownload = isComeFromDownload
    }

    private fun applySearch() {
        if (mEditText.text == null) {
            return
        }
        val query = mEditText.text.toString().trim()
        query.replace("\n", "")
        if (!mAllowEmptySearch && TextUtils.isEmpty(query)) {
            return
        }

        // Record at dispatch time (non-empty only — the store trims and drops blanks)
        mHistoryStore?.record(query)
        // Callback
        mHelper?.onApplySearch(query)
    }

    fun applySearch(hideKeyboard: Boolean) {
        if (hideKeyboard) {
            hideKeyBoard()
        }
        applySearch()
    }

    fun hideKeyBoard() {
        val manager = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        manager.hideSoftInputFromWindow(this.windowToken, 0)
    }

    override fun onClick(v: View) {
        when (v) {
            mTitleTextView -> mHelper?.onClickTitle()
            mMenuButton -> mHelper?.onClickLeftIcon()
            mActionButton -> onClickRightAction()
        }
    }

    private fun onClickRightAction() {
        if (clearHistoryMode) {
            confirmClearHistory()
            return
        }
        val hadText = !mEditText.text.isNullOrEmpty()
        mHelper?.onClickRightIcon()
        // A TalkBack user stays on this button after the ✕ empties the field,
        // and the button may then turn into "clear search history" under
        // them: move their focus to the field they will type in next.
        if (hadText && mEditText.text.isNullOrEmpty() && isTouchExploring()) {
            mEditText.performAccessibilityAction(AccessibilityNodeInfo.ACTION_ACCESSIBILITY_FOCUS, null)
        }
    }

    private fun isTouchExploring(): Boolean =
        (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as? AccessibilityManager)
            ?.isTouchExplorationEnabled == true

    override fun onEditorAction(v: TextView, actionId: Int, event: KeyEvent?): Boolean {
        if (v !== mEditText) return false
        return when (actionId) {
            EditorInfo.IME_ACTION_SEARCH -> {
                applySearch()
                true
            }
            EditorInfo.IME_NULL -> {
                // A hardware Enter reaches this listener twice: TextView calls it on
                // key DOWN and, because we consumed that, again on key UP. Apply once
                // (on DOWN, or when no key event is attached) but consume both, so
                // TextView never falls through to its advance-focus handling.
                if (event == null || event.action == KeyEvent.ACTION_DOWN) {
                    applySearch()
                }
                true
            }
            else -> false
        }
    }

    fun getState(): Int = mState

    fun setState(state: Int) {
        setState(state, true)
    }

    fun setState(state: Int, animation: Boolean) {
        if (mState != state) {
            val oldState = mState
            mState = state

            when (oldState) {
                STATE_NORMAL -> {
                    mViewTransition.showView(1, animation)
                    mEditText.requestFocus()
                    if (state == STATE_SEARCH_LIST) {
                        showImeAndSuggestionsList(animation)
                    }
                    mOnStateChangeListener?.onStateChange(this, state, oldState, animation)
                }
                STATE_SEARCH -> {
                    if (state == STATE_NORMAL) {
                        mViewTransition.showView(0, animation)
                    } else if (state == STATE_SEARCH_LIST) {
                        showImeAndSuggestionsList(animation)
                    }
                    mOnStateChangeListener?.onStateChange(this, state, oldState, animation)
                }
                STATE_SEARCH_LIST -> {
                    hideImeAndSuggestionsList(animation)
                    if (state == STATE_NORMAL) {
                        mViewTransition.showView(0, animation)
                    }
                    mOnStateChangeListener?.onStateChange(this, state, oldState, animation)
                }
                else -> {
                    mViewTransition.showView(1, animation)
                    mEditText.requestFocus()
                    if (state == STATE_SEARCH_LIST) {
                        showImeAndSuggestionsList(animation)
                    }
                    mOnStateChangeListener?.onStateChange(this, state, oldState, animation)
                }
            }
            // Leaving the list (e.g. back from the advanced search's list)
            // does not rebuild the suggestions, so re-check the icon here.
            updateRightAction()
        }
    }

    @JvmOverloads
    fun showImeAndSuggestionsList(animation: Boolean = true) {
        // Show ime
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(mEditText, 0)
        // update suggestion for show suggestions list
        updateSuggestions()
        // Show suggestions list
        if (animation) {
            val oa = ObjectAnimator.ofFloat(this, PROGRESS, 1f)
            oa.duration = ANIMATE_TIME
            oa.interpolator = AnimationUtils.FAST_SLOW_INTERPOLATOR
            oa.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationStart(animation: Animator) {
                    mListContainer.visibility = VISIBLE
                    mInAnimation = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    mInAnimation = false
                }
            })
            oa.setAutoCancel(true)
            oa.start()
        } else {
            mListContainer.visibility = VISIBLE
            setBarProgress(1f)
        }
    }

    private fun hideImeAndSuggestionsList(animation: Boolean = true) {
        // Hide ime
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(this.windowToken, 0)
        // Hide suggestions list
        if (animation) {
            val oa = ObjectAnimator.ofFloat(this, PROGRESS, 0f)
            oa.duration = ANIMATE_TIME
            oa.interpolator = AnimationUtils.SLOW_FAST_INTERPOLATOR
            oa.addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationStart(animation: Animator) {
                    mInAnimation = true
                }

                override fun onAnimationEnd(animation: Animator) {
                    mListContainer.visibility = GONE
                    mInAnimation = false
                }
            })
            oa.setAutoCancel(true)
            oa.start()
        } else {
            setBarProgress(0f)
            mListContainer.visibility = GONE
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        super.onLayout(changed, left, top, right, bottom)
        if (mListContainer.isVisible) {
            mWidth = right - left
            mHeight = bottom - top
        }
    }

    fun setBarProgress(progress: Float) {
        mProgress = progress
        invalidate()
    }

    fun getBarProgress(): Float = mProgress

    override fun draw(canvas: Canvas) {
        if (mInAnimation) {
            canvas.withSave {
                val bottom = MathUtils.lerp(mBaseHeight, mHeight, mProgress)
                mRect.set(0, 0, mWidth, bottom)
                clipRect(mRect)
                super@SearchBar.draw(this)
            }
        } else {
            super.draw(canvas)
        }
    }

    // TextWatcher
    override fun beforeTextChanged(s: CharSequence, start: Int, count: Int, after: Int) {
        // Empty
    }

    override fun onTextChanged(s: CharSequence, start: Int, before: Int, count: Int) {
        // Empty
    }

    override fun afterTextChanged(s: Editable) {
        updateSuggestions()
    }

    // SearchEditText.SearchEditTextListener
    override fun onClick() {
        mHelper?.onSearchEditTextClick()
    }

    override fun onBackPressed() {
        mHelper?.onSearchEditTextBackPressed()
    }

    override fun onSaveInstanceState(): Parcelable {
        val state = Bundle()
        state.putParcelable(STATE_KEY_SUPER, super.onSaveInstanceState())
        state.putInt(STATE_KEY_STATE, mState)
        return state
    }

    override fun onRestoreInstanceState(state: Parcelable) {
        if (state is Bundle) {
            super.onRestoreInstanceState(state.getParcelable(STATE_KEY_SUPER))
            setState(state.getInt(STATE_KEY_STATE), false)
        }
    }

    interface Helper {
        fun onClickTitle()
        fun onClickLeftIcon()
        fun onClickRightIcon()
        fun onSearchEditTextClick()
        fun onApplySearch(query: String)
        fun onSearchEditTextBackPressed()
    }

    interface OnStateChangeListener {
        fun onStateChange(searchBar: SearchBar, newState: Int, oldState: Int, animation: Boolean)
    }

    interface SuggestionProvider {
        fun providerSuggestions(text: String): List<Suggestion>?
    }

    /**
     * Synchronous view onto the per-profile search history. Reads must serve
     * from an in-memory snapshot (this runs on every keystroke); mutations
     * must reflect in subsequent reads immediately and persist asynchronously.
     */
    interface HistoryStore {
        fun recent(limit: Int): List<String>
        fun matching(prefix: String, limit: Int): List<String>
        fun record(query: String)
        fun delete(query: String)
        fun clear()
    }

    abstract class Suggestion {
        abstract fun getText(textSize: Float): CharSequence?
        abstract fun getText(textView: TextView): CharSequence?
        abstract fun onClick()
        abstract fun onLongClick()

        /** History rows render with a clock icon to distinguish them from tag suggestions. */
        open val isHistory: Boolean get() = false

        /** Invoked by the history row's dedicated delete button. No-op otherwise. */
        open fun onDeleteClick() {}
    }

    private inner class SuggestionAdapter(
        private val inflater: LayoutInflater
    ) : BaseAdapter() {

        override fun getCount(): Int = mSuggestionList.size

        override fun getItem(position: Int): Any = mSuggestionList[position]

        override fun getItemId(position: Int): Long = position.toLong()

        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val linearLayout: LinearLayout = if (convertView == null) {
                inflater.inflate(R.layout.search_suggestion_item, parent, false) as LinearLayout
            } else {
                convertView as LinearLayout
            }
            val hintView = linearLayout.findViewById<TextView>(R.id.hintView)
            val textView = linearLayout.findViewById<TextView>(R.id.textView)

            val suggestion = mSuggestionList[position]

            val hint = suggestion.getText(hintView) as? String
            val text = suggestion.getText(textView) as? String

            hintView.text = hint
            // Clock icon distinguishes history rows from tag suggestions
            // (triage decision, issue #13). Cleared on recycled rows.
            if (suggestion.isHistory) {
                hintView.setCompoundDrawablesRelativeWithIntrinsicBounds(
                    R.drawable.v_history_black_x24, 0, 0, 0
                )
                hintView.compoundDrawablePadding =
                    resources.getDimensionPixelOffset(R.dimen.search_history_icon_padding)
                TextViewCompat.setCompoundDrawableTintList(
                    hintView,
                    ColorStateList.valueOf(
                        context.attrColor(R.attr.drawableColorPrimary)
                    )
                )
            } else {
                hintView.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, 0, 0)
            }

            // Dedicated per-row delete for history entries (triage decision,
            // issue #14): row tap searches, ✕ deletes — long-press stays as a
            // secondary affordance. 48dp target + TalkBack description.
            val deleteButton = linearLayout.findViewById<TextView>(R.id.deleteButton)
            if (suggestion.isHistory) {
                deleteButton.isVisible = true
                deleteButton.text = "✕"
                deleteButton.contentDescription =
                    context.getString(R.string.cd_delete_search_history)
                deleteButton.setOnClickListener { suggestion.onDeleteClick() }
            } else {
                deleteButton.isVisible = false
                deleteButton.setOnClickListener(null)
            }

            if (text.isNullOrEmpty()) {
                textView.visibility = GONE
            } else {
                textView.visibility = VISIBLE
                textView.text = text
            }

            return linearLayout
        }
    }

    private inner class TagSuggestion(
        val show: String?,
        val mKeyword: String
    ) : Suggestion() {

        override fun getText(textSize: Float): CharSequence? = null

        override fun getText(textView: TextView): CharSequence? {
            return if (textView.id == R.id.hintView) {
                mKeyword
            } else {
                show
            }
        }

        /**
         * 无法替换中文
         */
        fun removeCommonSubstring(text1: String, text2: String): String {
            val m = text1.length
            var match = ""

            for (i in m - 1 downTo 0) {
                val tmp = text1.substring(i, m)
                if (!text2.contains(tmp)) {
                    break
                } else {
                    match = tmp
                }
            }

            return text1.substring(0, m - match.length)
        }

        fun replaceCommonSubstring(tagKey: String, editable: Editable): String {
            var key = tagKey
            if (editable.toString().contains(" ")) {
                val builder = StringBuilder(editable)
                val c = ' '
                while (builder[builder.length - 1] != c) {
                    builder.deleteCharAt(builder.length - 1)
                }

                while (builder.isNotEmpty() && builder[builder.length - 1] == c) {
                    builder.deleteCharAt(builder.length - 1)
                }

                builder.append("  ").append(tagKey)
                key = builder.toString()
            }
            return key
        }

        override fun onClick() {
            val editable = mEditText.text
            if (editable != null) {
                val tagKey = rebuildKeyword(mKeyword)
                val newText = replaceCommonSubstring(tagKey, editable)
                mEditText.setText(newText)
                mEditText.setSelection(mEditText.text!!.length)
            }
        }

        private fun rebuildKeyword(key: String): String {
            val strings = splitNamespace(key)
            if (strings.size != 2) {
                return key
            }
            val tagName = strings[1]
            if (isComeFromDownload) {
                val groupName = strings[0]
                return "$groupName:$tagName"
            }
            if (NAMESPACE_TO_PREFIX.containsKey(strings[0])) {
                val groupName = NAMESPACE_TO_PREFIX[strings[0]]
                return "$groupName\"$tagName\$\""
            } else {
                return key
            }
        }

        override fun onLongClick() {
            // Tag suggestions are not history entries — nothing to delete.
            // (The legacy SearchDatabase path deleted a same-text history row
            // here, an accident of the shared store.)
        }
    }

    private inner class HistorySuggestion(
        private val mQuery: String
    ) : Suggestion() {

        override val isHistory: Boolean get() = true

        override fun getText(textSize: Float): CharSequence? = null

        override fun getText(textView: TextView): CharSequence? {
            return if (textView.id == R.id.hintView) {
                mQuery
            } else {
                null
            }
        }

        override fun onClick() {
            mEditText.setText(mQuery)
            mEditText.setSelection(mEditText.text!!.length)
        }

        override fun onLongClick() {
            mHistoryStore?.delete(mQuery)
            updateSuggestions(false)
        }

        override fun onDeleteClick() {
            mHistoryStore?.delete(mQuery)
            updateSuggestions(false)
        }
    }
}
