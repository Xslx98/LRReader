package com.lanraragi.reader.ui.reader

import android.view.ContextThemeWrapper
import android.widget.Spinner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.appcompat.widget.SwitchCompat
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.reading.ReaderLayout
import com.lanraragi.reader.settings.ReadingSettings as Keys
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class BookLayoutEditorTest {
    private val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme_Gallery)
    private val defaults = ReaderLayout(1, 2, 0, 0, firstAlone = true, split = true, straighten = true)

    @Test fun lateFollowRefreshesLabelsAndSplitAvailability() = kotlinx.coroutines.test.runTest {
        val editor = BookLayoutEditor(context, defaults, emptyMap()) {}
        var mapped = 1
        editor.directionControls({ "label" }, { mapped }, { "" }, this)
        val split = editor.view.findViewById<SwitchCompat>(R.id.split_wide_pages)
        assertTrue(split.isEnabled)
        mapped = 2
        editor.refreshDirection()
        assertFalse(split.isEnabled)
        val spinner = editor.view.findViewById<Spinner>(R.id.reading_direction)
        val label = context.resources.getStringArray(R.array.reading_direction_entries)[2]
        assertTrue(spinner.selectedItem.toString().endsWith(label))
        mapped = 1
        editor.refreshDirection()
        assertTrue(split.isEnabled)
        assertEquals(4, spinner.count)
    }

    @Test fun resetNeverUnmutesOrChangesAnIndependentType() {
        val changes = mutableListOf<Map<String, Int?>>()
        val editor = BookLayoutEditor(context, defaults, mapOf(
            "comic_mute" to 1, "comic_type" to 2, Keys.KEY_READING_DIRECTION to 0,
        )) { changes.add(it) }
        editor.reset()
        assertEquals(setOf(Keys.KEY_READING_DIRECTION), changes.single().keys)
        assertNull(changes.single()[Keys.KEY_READING_DIRECTION])
    }

    @Test
    fun delayedLayoutAttachesOnceWhenVisibleOrNeverIfDestroyed() {
        for (visible in listOf(true, false)) {
            val owner = object : LifecycleOwner {
                override val lifecycle = LifecycleRegistry(this)
            }
            val state = owner.lifecycle
            state.currentState = Lifecycle.State.CREATED
            val calls = mutableListOf<Boolean>()
            owner.lifecycleScope.launch { state.attachVisibleReader { calls.add(it) } }
            assertTrue(calls.isEmpty())
            if (visible) {
                state.currentState = Lifecycle.State.STARTED
                assertEquals(listOf(false), calls)
                state.currentState = Lifecycle.State.RESUMED
            }
            state.currentState = Lifecycle.State.DESTROYED
            assertEquals(if (visible) listOf(false) else emptyList<Boolean>(), calls)
        }
    }

    @Test
    fun onlyChosenControlsBecomeLocalAndSplitPreferenceSurvivesStrip() {
        val changes = mutableListOf<Map<String, Int?>>()
        val editor = BookLayoutEditor(context, defaults, emptyMap()) { changes.add(it) }
        val direction = editor.view.findViewById<Spinner>(R.id.reading_direction)
        val split = editor.view.findViewById<SwitchCompat>(R.id.split_wide_pages)
        assertTrue(changes.isEmpty())
        fun select(position: Int) {
            direction.setSelection(position)
            direction.onItemSelectedListener!!.onItemSelected(direction, null, position, position.toLong())
        }
        select(1)
        assertEquals(mapOf(Keys.KEY_READING_DIRECTION to 1), changes.single())
        select(2)
        assertFalse(split.isEnabled)
        assertTrue(split.isChecked)
        select(3)
        assertTrue(split.isEnabled)
        assertEquals(mapOf(Keys.KEY_READING_DIRECTION to null), changes.last())
        split.performClick()
        assertEquals(mapOf(Keys.KEY_SPLIT_WIDE_PAGES to 0), changes.last())
        split.isChecked = true
        assertEquals(mapOf(Keys.KEY_SPLIT_WIDE_PAGES to 1), changes.last())
        assertTrue(editor.view.findViewById<SwitchCompat>(R.id.straighten_sideways).isEnabled)
        editor.reset()
        assertEquals(mapOf(Keys.KEY_SPLIT_WIDE_PAGES to null), changes.last())
    }
}
