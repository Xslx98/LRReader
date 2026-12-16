package com.lanraragi.reader.ui.scene.gallery.detail

import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.core.view.children
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.domain.TagGroup
import com.lanraragi.reader.Settings
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The tag behind a chip is what the tag search, copy and the long-press dialog use. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class GalleryTagHelperTest {

    private val context =
        ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme_Main)

    @Before
    fun setUp() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun `a chip carries the tag the server stores, a bare one without the display bucket`() {
        val layout = LinearLayout(context)
        val none = View.OnClickListener { }
        val groups = listOf(
            TagGroup("artist", listOf("two words")),
            TagGroup("misc", listOf("full color")),
        )

        GalleryTagHelper.appendTagGroups(
            context, LayoutInflater.from(context), layout, groups, none, { false },
        )

        assertEquals(listOf("artist:two words", "full color"), chipTags(layout))
    }

    private fun chipTags(view: View): List<String> =
        listOfNotNull(view.getTag(R.id.tag) as? String) +
            ((view as? ViewGroup)?.children?.flatMap { chipTags(it) }?.toList() ?: emptyList())
}
