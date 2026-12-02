package com.lanraragi.reader.ui.reader

import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import com.lanraragi.reader.widget.ReversibleSeekBar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/**
 * The return button floats up after a jump, takes the reader back once, and
 * leaves with the next page turn; the slider marks the page it goes back to.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class ReaderReturnControllerTest {

    private val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme_Gallery)
    private fun newButton() = TextView(context).apply { visibility = View.INVISIBLE }
    private val button = newButton()
    private val seekBar = ReversibleSeekBar(context).apply { max = 539 }
    private val returned = mutableListOf<ReaderReturnPoint>()
    private var memberTitle: String? = null

    private fun newController(button: TextView = this.button) =
        ReaderReturnController(button, seekBar, { memberTitle }) { returned += it }

    private val controller = newController()

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))

    private val buttonShown: Boolean get() = button.visibility == View.VISIBLE

    @Test
    fun `a jump shows the way back and a tap takes it once`() {
        controller.onJump(first = 11, last = 11, fraction = 0.25f, target = 199)
        controller.onPageShown(first = 199, size = 540)
        settle()
        assertEquals(true, buttonShown)
        assertEquals("12", button.text.toString())
        assertEquals(11, seekBar.markProgress)

        button.performClick()
        button.performClick()
        settle()
        assertEquals(listOf(ReaderReturnPoint(11, 0.25f, landed = 199)), returned)
        assertEquals(false, buttonShown)
        assertEquals(-1, seekBar.markProgress)
        assertNull(controller.point)
    }

    @Test
    fun `the page turn after the landing takes the button away`() {
        controller.onJump(first = 11, last = 11, fraction = 0f, target = 199)
        controller.onPageShown(first = 199, size = 540)
        controller.onPageShown(first = 200, size = 540)
        settle()
        assertEquals(false, buttonShown)
        assertEquals(-1, seekBar.markProgress)
    }

    @Test
    fun `no jump, no button`() {
        controller.onPageShown(first = 0, size = 540)
        controller.onPageShown(first = 1, size = 540)
        settle()
        assertEquals(false, buttonShown)
    }

    @Test
    fun `a slider drag hides the button under its page bubble`() {
        controller.onJump(first = 11, last = 11, fraction = 0f, target = 199)
        settle()
        controller.setTracking(true)
        settle()
        assertEquals(false, buttonShown)
        controller.setTracking(false)
        settle()
        assertEquals(true, buttonShown)
    }

    @Test
    fun `a tank names the member it goes back to`() {
        memberTitle = "Volume 2"
        controller.onJump(first = 11, last = 11, fraction = 0f, target = 199)
        assertEquals(
            context.getString(R.string.reader_return_to_member_page, 12, "Volume 2"),
            button.contentDescription,
        )
        memberTitle = null
        controller.onJump(first = 300, last = 300, fraction = 0f, target = 5)
        assertEquals(context.getString(R.string.reader_return_to_page, 301), button.contentDescription)
    }

    @Test
    fun `the way back outlives a recreated reader`() {
        controller.onJump(first = 11, last = 11, fraction = 0.5f, target = 199)
        controller.onPageShown(first = 199, size = 540)
        val state = Bundle().also(controller::save)

        val recreatedButton = newButton()
        val restored = newController(recreatedButton).apply { restore(state) }
        assertEquals(ReaderReturnPoint(11, 0.5f, landed = 199), restored.point)
        assertEquals(View.VISIBLE, recreatedButton.visibility)
        restored.onPageShown(first = 199, size = 540)
        assertEquals("the restored landing page is no page turn", 11, restored.point?.page0)
    }

    @Test
    fun `nothing to come back to restores nothing`() {
        val recreatedButton = newButton()
        val restored = newController(recreatedButton).apply { restore(Bundle().also(controller::save)) }
        assertNull(restored.point)
        assertEquals(View.INVISIBLE, recreatedButton.visibility)
    }
}
