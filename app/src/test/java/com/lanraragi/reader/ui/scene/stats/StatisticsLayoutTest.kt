package com.lanraragi.reader.ui.scene.stats

import android.content.Context
import android.os.Parcelable
import android.util.SparseArray
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import org.junit.Assert.assertNotNull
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
}
