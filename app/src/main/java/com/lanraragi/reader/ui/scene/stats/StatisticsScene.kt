package com.lanraragi.reader.ui.scene.stats

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.view.isVisible
import androidx.lifecycle.ViewModelProvider
import com.google.android.material.appbar.MaterialToolbar
import com.lanraragi.reader.R
import com.lanraragi.reader.settings.AppearanceSettings
import com.lanraragi.reader.ui.collectFlow
import com.lanraragi.reader.ui.list.ListScreenState
import com.lanraragi.reader.ui.scene.BaseScene

/**
 * Statistics page: what was read (issue #18) and what the library holds, on
 * two sides of one switch. Opens on the side shown last.
 */
class StatisticsScene : BaseScene() {

    private var reading: ReadingStatsBinder? = null
    private var library: LibraryStatsController? = null
    private var readingPage: View? = null
    private var libraryPage: View? = null
    private var readingTab: View? = null
    private var libraryTab: View? = null

    private lateinit var readingModel: ReadingStatsViewModel
    private lateinit var libraryModel: LibraryStatsViewModel

    override fun getNavCheckedItem(): Int = R.id.nav_stats

    override fun onCreateView2(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.scene_statistics, container, false)
        val provider = ViewModelProvider(this)
        readingModel = provider[ReadingStatsViewModel::class.java]
        libraryModel = provider[LibraryStatsViewModel::class.java]

        view.findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { onBackPressed() }
        val readingView = view.findViewById<View>(R.id.stats_reading_page).also { readingPage = it }
        val libraryView = view.findViewById<View>(R.id.stats_library_page).also { libraryPage = it }
        readingTab = view.findViewById<View>(R.id.stats_tab_reading).apply { setOnClickListener { pick(false) } }
        libraryTab = view.findViewById<View>(R.id.stats_tab_library).apply { setOnClickListener { pick(true) } }

        val actions = SceneTagActions(this)
        val binder = ReadingStatsBinder(readingView, readingModel::load, actions).also { reading = it }
        collectFlow(viewLifecycleOwner, readingModel.state, binder::render)
        collectFlow(viewLifecycleOwner, readingModel.tagPreference, binder::bindPreference)
        library = LibraryStatsController(this, libraryView, libraryModel, actions)

        // A rotation keeps the ViewModel and its state (an error stays with its
        // retry); a new view otherwise (first open, coming back to this
        // screen, a restore after process death) loads.
        if (savedInstanceState == null || readingModel.state.value is ListScreenState.Loading) {
            readingModel.load()
        }
        return view
    }

    override fun onResume() {
        super.onResume()
        // Tag translations can have been switched in the settings.
        reading?.bindPreference(readingModel.tagPreference.value)
        show(AppearanceSettings.getStatsShowLibrary())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        reading = null
        library = null
        readingPage = null
        libraryPage = null
        readingTab = null
        libraryTab = null
    }

    private fun pick(library: Boolean) {
        AppearanceSettings.putStatsShowLibrary(library)
        hideSoftInput()
        show(library)
    }

    private fun show(showLibrary: Boolean) {
        readingPage?.isVisible = !showLibrary
        libraryPage?.isVisible = showLibrary
        readingTab?.isSelected = !showLibrary
        libraryTab?.isSelected = showLibrary
        if (showLibrary) library?.onShown()
        invalidateBack()
    }

    override fun hasInSceneBack(): Boolean = libraryPage?.isVisible == true && libraryModel.canStepBack

    override fun onBackPressed() {
        if (hasInSceneBack()) libraryModel.stepBack() else super.onBackPressed()
    }
}
