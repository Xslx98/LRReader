package com.lanraragi.reader.ui.reader

import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.reader.ReaderStaticsRule
import com.lanraragi.reader.Settings
import com.lanraragi.reader.settings.ReadingSettings
import com.lanraragi.reader.ui.reader.ReaderTestGallery.Companion.BACK
import com.lanraragi.reader.ui.reader.ReaderTestGallery.Companion.FORWARD
import com.lanraragi.reader.ui.reader.ReaderTestGallery.Companion.STAYED
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Which way each key, volume key and mouse wheel notch moves the reader, in
 * every reading direction. "Forward" is the next page in reading order: the
 * page to the left when reading right to left, further down the long strip.
 *
 * The volume keys' "reverse" setting once worked only when reading right to
 * left (see [GalleryInputHandler.handleKeyDown]); every row here runs in all
 * three directions.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderInputDirectionTest(private val layoutMode: Int) {

    @get:Rule
    val readerStatics = ReaderStaticsRule()

    private val input = GalleryInputHandler(object : GalleryInputHandler.Callback {
        override fun onTapMenuArea() = Unit
    })
    private lateinit var gallery: ReaderTestGallery
    private var volumePage = false
    private var reverseVolume = false

    private val rtl get() = layoutMode == GalleryView.LAYOUT_RIGHT_TO_LEFT

    @Before
    fun setUp() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
        volumePage = ReadingSettings.getVolumePage()
        reverseVolume = ReadingSettings.getReverseVolumePage()
        gallery = ReaderTestGallery(layoutMode)
        input.galleryView = gallery.view
        input.layoutMode = layoutMode
    }

    @After
    fun tearDown() {
        ReadingSettings.putVolumePage(volumePage)
        ReadingSettings.putReverseVolumePage(reverseVolume)
        input.shutdown()
    }

    private fun key(keyCode: Int): String {
        var used = false
        val move = gallery.moveOf { used = input.handleKeyDown(keyCode, KeyEvent(KeyEvent.ACTION_DOWN, keyCode)) }
        assertEquals("key $keyCode is used exactly when it moved the page", move != STAYED, used)
        return move
    }

    /** One notch of the mouse wheel; [axis] > 0 is the wheel turned away from the user. */
    private fun wheel(axis: Float): String = gallery.moveOf {
        val now = SystemClock.uptimeMillis()
        val coords = MotionEvent.PointerCoords().apply { setAxisValue(MotionEvent.AXIS_VSCROLL, axis) }
        val props = MotionEvent.PointerProperties().apply { toolType = MotionEvent.TOOL_TYPE_MOUSE }
        val event = MotionEvent.obtain(
            now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(props), arrayOf(coords),
            0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
        )
        assertTrue("the wheel is used", input.handleGenericMotion(null, event))
        event.recycle()
    }

    @Test
    fun `volume down is the next page and volume up the previous one`() {
        ReadingSettings.putVolumePage(true)
        ReadingSettings.putReverseVolumePage(false)

        assertEquals(FORWARD, key(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertEquals(BACK, key(KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test
    fun `reversed volume keys swap in every reading direction`() {
        ReadingSettings.putVolumePage(true)
        ReadingSettings.putReverseVolumePage(true)

        assertEquals(BACK, key(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertEquals(FORWARD, key(KeyEvent.KEYCODE_VOLUME_UP))
    }

    @Test
    fun `volume keys are left to the system when volume paging is off`() {
        ReadingSettings.putVolumePage(false)

        assertEquals(STAYED, key(KeyEvent.KEYCODE_VOLUME_DOWN))
        assertEquals(STAYED, key(KeyEvent.KEYCODE_VOLUME_UP))
        assertFalse(input.isReaderKey(KeyEvent.KEYCODE_VOLUME_DOWN))
    }

    @Test
    fun `page down and the down arrow are the next page, page up and the up arrow the previous one`() {
        assertEquals(FORWARD, key(KeyEvent.KEYCODE_PAGE_DOWN))
        assertEquals(BACK, key(KeyEvent.KEYCODE_PAGE_UP))
        assertEquals(FORWARD, key(KeyEvent.KEYCODE_DPAD_DOWN))
        assertEquals(BACK, key(KeyEvent.KEYCODE_DPAD_UP))
    }

    /** The side arrows follow the screen: left is the next page only when reading right to left. */
    @Test
    fun `the left and right arrows turn towards their side of the screen`() {
        assertEquals(if (rtl) FORWARD else BACK, key(KeyEvent.KEYCODE_DPAD_LEFT))
        assertEquals(if (rtl) BACK else FORWARD, key(KeyEvent.KEYCODE_DPAD_RIGHT))
    }

    /**
     * As shipped since the first release: the wheel turned away from the user
     * goes forward and towards the user goes back, the same in every reading
     * direction.
     */
    @Test
    fun `a wheel notch means the same reading direction in every layout`() {
        assertEquals(FORWARD, wheel(1f))
        assertEquals(BACK, wheel(-1f))
    }

    /** TalkBack reads the label and runs the action: "Next page" must not go back. */
    @Test
    fun `the page surface's accessibility actions turn the page the way their labels say`() {
        val surface = View(ApplicationProvider.getApplicationContext())
        ReaderChromeController.bindSurfaceActions(surface, input)

        assertEquals(FORWARD, gallery.moveOf { perform(surface, "Next page") })
        assertEquals(BACK, gallery.moveOf { perform(surface, "Previous page") })
    }

    private fun perform(surface: View, label: String) {
        val action = AccessibilityNodeInfoCompat.wrap(surface.createAccessibilityNodeInfo())
            .actionList.single { it.label == label }
        assertTrue(ViewCompat.performAccessibilityAction(surface, action.id, null))
    }

    companion object {
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "layoutMode={0}")
        fun modes(): List<Array<Any>> = listOf(
            arrayOf(GalleryView.LAYOUT_RIGHT_TO_LEFT),
            arrayOf(GalleryView.LAYOUT_LEFT_TO_RIGHT),
            arrayOf(GalleryView.LAYOUT_TOP_TO_BOTTOM),
        )
    }
}
