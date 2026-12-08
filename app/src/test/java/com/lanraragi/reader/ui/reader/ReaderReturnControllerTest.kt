package com.lanraragi.reader.ui.reader

import android.os.Bundle
import android.os.Looper
import android.view.View
import android.widget.TextView
import androidx.appcompat.view.ContextThemeWrapper
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.ScrollPosition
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
        val token = controller.onJump(reportedFirst = 11, reportedLast = 11, scroll = ScrollPosition(11, 0.25f), target = 199)
        controller.onJumpLanded(first = 199, last = 199, token = token, size = 540)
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
        val token = controller.onJump(reportedFirst = 11, reportedLast = 11, scroll = ScrollPosition(11, 0f), target = 199)
        controller.onJumpLanded(first = 199, last = 199, token = token, size = 540)
        controller.onPageShown(first = 200, last = 200, size = 540)
        settle()
        assertEquals(false, buttonShown)
        assertEquals(-1, seekBar.markProgress)
    }

    @Test
    fun `no jump, no button`() {
        controller.onPageShown(first = 0, last = 0, size = 540)
        controller.onPageShown(first = 1, last = 1, size = 540)
        settle()
        assertEquals(false, buttonShown)
    }

    @Test
    fun `a slider drag hides the button under its page bubble`() {
        controller.onJump(reportedFirst = 11, reportedLast = 11, scroll = ScrollPosition(11, 0f), target = 199)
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
        controller.onJump(reportedFirst = 11, reportedLast = 11, scroll = ScrollPosition(11, 0f), target = 199)
        assertEquals(
            context.getString(R.string.reader_return_to_member_page, 12, "Volume 2"),
            button.contentDescription,
        )
        memberTitle = null
        controller.onJump(reportedFirst = 300, reportedLast = 300, scroll = ScrollPosition(300, 0f), target = 5)
        assertEquals(context.getString(R.string.reader_return_to_page, 301), button.contentDescription)
    }

    @Test
    fun `the way back outlives a recreated reader`() {
        val token = controller.onJump(reportedFirst = 11, reportedLast = 11, scroll = ScrollPosition(11, 0.5f), target = 199)
        controller.onJumpLanded(first = 199, last = 199, token = token, size = 540)
        val state = Bundle().also(controller::save)

        val recreatedButton = newButton()
        val restored = newController(recreatedButton).apply { restore(state) }
        assertEquals(ReaderReturnPoint(11, 0.5f, landed = 199), restored.point)
        assertEquals(View.VISIBLE, recreatedButton.visibility)
        restored.onPageShown(first = 199, last = 199, size = 540)
        assertEquals("the restored landing page is no page turn", 11, restored.point?.page0)
    }

    @Test
    fun `a page report before the landing does not end the offer`() {
        val token = controller.onJump(reportedFirst = 11, reportedLast = 11, scroll = ScrollPosition(11, 0f), target = 199)
        // Queued before the jump: page 12 after a key turn.
        controller.onPageShown(first = 12, last = 12, size = 540)
        controller.onJumpLanded(first = 199, last = 199, token = token, size = 540)
        controller.onPageShown(first = 199, last = 199, size = 540)
        settle()
        assertEquals(true, buttonShown)
        assertEquals(199, controller.point?.landed)
    }

    @Test
    fun `an older jump's landing report is stale`() {
        val old = controller.onJump(reportedFirst = 11, reportedLast = 11, scroll = ScrollPosition(11, 0f), target = 199)
        val token = controller.onJump(reportedFirst = 11, reportedLast = 11, scroll = ScrollPosition(11, 0f), target = 300)
        controller.onJumpLanded(first = 199, last = 199, token = old, size = 540)
        assertEquals(ReaderReturnPoint.NOT_LANDED, controller.point?.landed)
        controller.onJumpLanded(first = 300, last = 300, token = token, size = 540)
        assertEquals(300, controller.point?.landed)
    }

    @Test
    fun `a jump that did not move takes the button away`() {
        val token = controller.onJump(reportedFirst = 97, reportedLast = 97, scroll = ScrollPosition(97, 0f), target = 99)
        controller.onJumpLanded(first = 97, last = 97, token = token, size = 100)
        settle()
        assertEquals(false, buttonShown)
        assertNull(controller.point)
    }

    @Test
    fun `a point saved before its landing lands on the first report after the restore`() {
        controller.onJump(reportedFirst = 11, reportedLast = 11, scroll = ScrollPosition(11, 0f), target = 199)
        val state = Bundle().also(controller::save)

        val restored = newController(newButton()).apply { restore(state) }
        restored.onPageShown(first = 199, last = 199, size = 540)
        assertEquals(199, restored.point?.landed)
        assertNull("and the next turn ends it", restored.apply { onPageShown(200, 200, 540) }.point)
    }

    @Test
    fun `nothing to come back to restores nothing`() {
        val recreatedButton = newButton()
        val restored = newController(recreatedButton).apply { restore(Bundle().also(controller::save)) }
        assertNull(restored.point)
        assertEquals(View.INVISIBLE, recreatedButton.visibility)
    }
}
