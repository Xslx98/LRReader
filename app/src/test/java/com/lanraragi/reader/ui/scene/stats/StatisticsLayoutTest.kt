package com.lanraragi.reader.ui.scene.stats

import android.content.Context
import android.os.Parcelable
import android.util.SparseArray
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.stats.TagStat
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The two pages of the statistics screen live in one view tree. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class StatisticsLayoutTest {

    private fun inflate(): View {
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Context>(), R.style.AppTheme_Main)
        return LayoutInflater.from(context).inflate(R.layout.scene_statistics, null)
    }

    /**
     * View state is saved by id, and both pages have the slots of a
     * StateListLayout: coming back to the screen used to hand one page's
     * scroll state to the other's view and crash.
     */
    @Test
    fun savedViewState_canBeRestored() {
        val state = SparseArray<Parcelable>()
        inflate().saveHierarchyState(state)

        val restored = inflate()
        restored.restoreHierarchyState(state)

        assertNotNull(restored.findViewById(R.id.stats_rows))
    }

    /** Longer than a line in several languages; it used to lose its end. */
    @Test
    fun theNoteAboutMissingHistory_isShownInFull() {
        val page = inflate()
        val actions = object : TagActions {
            override fun onTagClick(tag: TagStat) = Unit
            override fun onTagLongClick(tag: TagStat) = Unit
        }
        ReadingStatsBinder(page, {}, actions).bindPreference(TagPreference("Home", emptyList()))

        val note = page.findViewById<ViewGroup>(R.id.tag_preference_container).getChildAt(0) as TextView
        assertEquals(note.context.getString(R.string.stats_tag_preference_none), note.text.toString())
        assertTrue("at most ${note.maxLines} lines", note.maxLines > 5)
    }
}
