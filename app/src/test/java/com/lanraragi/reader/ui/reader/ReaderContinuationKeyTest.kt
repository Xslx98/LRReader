package com.lanraragi.reader.ui.reader

import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.InputEvent
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.GalleryView
import com.lanraragi.reader.R
import com.lanraragi.reader.ReaderStaticsRule
import com.lanraragi.reader.Settings
import com.lanraragi.reader.reading.NextArchiveResolver
import com.lanraragi.reader.reading.ReadingContext
import com.lanraragi.reader.reading.ReadingContextStore
import com.lanraragi.reader.testArchive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.time.Duration

/**
 * Issue #110: while the end-of-book panel shows, a page key or the mouse
 * wheel closes it, as Back does, instead of turning the page behind it, the
 * first key after a touch is not spent on moving focus, and DPAD_UP/DOWN
 * reach the panel's buttons; the rest of a wheel burst that closed it turns
 * no page either. Events go through the window's real input
 * pipeline, which is where leaving touch mode used to eat that key, and
 * through the reader's own routing to a real page view.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReaderContinuationKeyTest {

    @get:Rule
    val readerStatics = ReaderStaticsRule()

    /**
     * Stands in for GalleryActivity: the panel over a page, and the reader's
     * own input routing ([ReaderInputRouter]) in front of a real page view.
     */
    class Host : AppCompatActivity() {
        lateinit var continuation: ReaderContinuationController
        lateinit var page: View
        val input = GalleryInputHandler(object : GalleryInputHandler.Callback {
            override fun onTapMenuArea() {}
        })
        private val router = ReaderInputRouter(input) { continuation }
        private val gallery = ReaderTestGallery(GalleryView.LAYOUT_LEFT_TO_RIGHT)
        private var shownAt = gallery.position()
        var pageTurns = 0
            private set
        val launched = mutableListOf<String>()

        override fun onCreate(savedInstanceState: Bundle?) {
            setTheme(R.style.AppTheme_Gallery_Dark)
            super.onCreate(savedInstanceState)
            input.galleryView = gallery.view
            input.layoutMode = gallery.layoutMode
            val root = FrameLayout(this)
            page = View(this)
            // The GL view's wheel listener, as GalleryActivity wires it.
            page.setOnGenericMotionListener(router::onGenericMotion)
            root.addView(page)
            layoutInflater.inflate(R.layout.reader_continuation_panel, root, true)
            setContentView(root)
            continuation = ReaderContinuationController(
                root = root.findViewById(R.id.continuation_scrim),
                scope = lifecycleScope,
                resolver = NextArchiveResolver(OkHttpClient()),
                launchNext = { launched += it.arcid },
            )
            continuation.setCurrentArchive(ARCID)
        }

        override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean =
            router.onKeyDown(keyCode, event) || super.onKeyDown(keyCode, event)

        /** After each input event: counts it when the page view moved. */
        fun countPageTurn() {
            val now = gallery.position()
            if (now != shownAt) pageTurns++
            shownAt = now
        }
    }

    private lateinit var host: Host

    @Before
    fun setUp() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
        // The only archive in the list: the panel says it is the end.
        ReadingContextStore.publish(
            ReadingContext.LocalList(ReadingContext.LocalList.Kind.DOWNLOADS, listOf(archive()), ARCID),
        )
        // The panel debounces events less than half a second after boot.
        ShadowSystemClock.advanceBy(Duration.ofSeconds(1))
        host = Robolectric.buildActivity(Host::class.java).setup().visible().get()
        // Keys reach only a window that has the input focus.
        ReflectionHelpers.callInstanceMethod<Unit>(
            viewRoot(), "windowFocusChanged",
            ClassParameter.from(Boolean::class.javaPrimitiveType, true),
            ClassParameter.from(Boolean::class.javaPrimitiveType, false),
        )
        idle()
    }

    @After
    fun tearDown() {
        host.input.shutdown()
        ReadingContextStore.clear()
    }

    @Test
    fun `the first page key after a touch closes the panel without turning the page`() {
        touchThePage()
        assertTrue("precondition: a touch put the window in touch mode", host.page.isInTouchMode)
        host.continuation.onEndOfBookEvent(atLastPage = true)
        idle()
        assertTrue("precondition: the panel shows", host.continuation.isShowing)

        key(KeyEvent.KEYCODE_PAGE_DOWN)

        assertFalse("the first key closed the panel", host.continuation.isShowing)
        assertEquals("no page turned behind the panel", 0, host.pageTurns)

        key(KeyEvent.KEYCODE_PAGE_DOWN)
        assertEquals("with the panel closed, keys turn pages again", 1, host.pageTurns)
    }

    @Test
    fun `an arrow key closes the panel shown while keys were in use`() {
        key(KeyEvent.KEYCODE_DPAD_LEFT)
        assertEquals(1, host.pageTurns)
        host.continuation.onEndOfBookEvent(atLastPage = true)
        idle()
        assertTrue("precondition: the panel shows", host.continuation.isShowing)

        key(KeyEvent.KEYCODE_DPAD_LEFT)

        assertFalse("the key closed the panel", host.continuation.isShowing)
        assertEquals("no page turned behind the panel", 1, host.pageTurns)
    }

    @Test
    fun `the first tap on the scrim closes the panel after a key focused a button`() {
        host.continuation.onEndOfBookEvent(atLastPage = true)
        idle()
        // Where Tab moves the focus from the scrim.
        val back = host.findViewById<Button>(R.id.continuation_secondary)
        assertTrue("precondition: the button takes the focus", back.requestFocus())
        assertFalse("precondition: keys are in use", back.isInTouchMode)

        touch(SCRIM_X, SCRIM_Y)

        assertFalse("the first tap closed the panel", host.continuation.isShowing)
    }

    @Test
    fun `the mouse wheel closes the panel without turning the page`() {
        host.continuation.onEndOfBookEvent(atLastPage = true)
        idle()
        assertTrue("precondition: the panel shows", host.continuation.isShowing)

        wheel()

        assertFalse("the wheel closed the panel", host.continuation.isShowing)
        assertEquals("no page turned behind the panel", 0, host.pageTurns)

        quietWheelGap()
        wheel()
        assertEquals("with the panel closed, the wheel turns pages again", 1, host.pageTurns)
    }

    @Test
    fun `the rest of a wheel burst that closed the panel turns no page`() {
        host.continuation.onEndOfBookEvent(atLastPage = true)
        idle()
        assertTrue("precondition: the panel shows", host.continuation.isShowing)

        wheel()
        assertFalse("the first event of the burst closed the panel", host.continuation.isShowing)
        // A trackpad burst: one event per frame, then a slower tail whose
        // events are each under the quiet gap apart but together span more.
        repeat(5) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(16))
            wheel()
        }
        repeat(3) {
            ShadowSystemClock.advanceBy(Duration.ofMillis(ReaderContinuationController.WHEEL_QUIET_MS - 50))
            wheel()
        }
        assertEquals("the burst turned no page", 0, host.pageTurns)

        quietWheelGap()
        wheel()
        assertEquals("a wheel event after the quiet gap turns the page", 1, host.pageTurns)
    }

    @Test
    fun `a page key right after the wheel closed the panel turns the page`() {
        host.continuation.onEndOfBookEvent(atLastPage = true)
        idle()
        wheel()
        assertFalse("precondition: the wheel closed the panel", host.continuation.isShowing)

        key(KeyEvent.KEYCODE_PAGE_DOWN)

        assertEquals("keys are not part of the wheel's quiet window", 1, host.pageTurns)
    }

    @Test
    fun `DPAD_DOWN focuses Read next and Enter on it opens the next archive`() {
        publishNextArchive()
        touchThePage()
        host.continuation.onEndOfBookEvent(atLastPage = true)
        idle()
        val readNext = host.findViewById<Button>(R.id.continuation_primary)
        val back = host.findViewById<Button>(R.id.continuation_secondary)
        assertEquals("precondition: the panel offers the next archive", View.VISIBLE, readNext.visibility)

        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue("the first DPAD_DOWN after a touch focused Read next", readNext.isFocused)
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue("DPAD_DOWN moved on to Back", back.isFocused)
        key(KeyEvent.KEYCODE_DPAD_UP)
        assertTrue("DPAD_UP moved back to Read next", readNext.isFocused)
        assertTrue("moving the focus kept the panel open", host.continuation.isShowing)

        key(KeyEvent.KEYCODE_ENTER)

        assertEquals("Enter opened the next archive", listOf(NEXT_ARCID), host.launched)
        assertEquals("no page turned behind the panel", 0, host.pageTurns)
    }

    @Test
    fun `DPAD_LEFT on a focused button closes the panel without turning the page`() {
        publishNextArchive()
        host.continuation.onEndOfBookEvent(atLastPage = true)
        idle()
        key(KeyEvent.KEYCODE_DPAD_DOWN)
        assertTrue(
            "precondition: Read next has the focus",
            host.findViewById<Button>(R.id.continuation_primary).isFocused,
        )

        key(KeyEvent.KEYCODE_DPAD_LEFT)

        assertFalse("the page key closed the panel", host.continuation.isShowing)
        assertEquals("no page turned behind the panel", 0, host.pageTurns)
        assertTrue("the button did not act on the key", host.launched.isEmpty())
    }

    /** Two archives in the list: the panel offers the second one. */
    private fun publishNextArchive() {
        ReadingContextStore.publish(
            ReadingContext.LocalList(
                ReadingContext.LocalList.Kind.DOWNLOADS,
                listOf(archive(), archive(NEXT_ARCID)),
                ARCID,
            ),
        )
    }

    private fun touchThePage() = touch(SCRIM_X, SCRIM_Y)

    /** No wheel event for as long as the panel needs to end a burst. */
    private fun quietWheelGap() =
        ShadowSystemClock.advanceBy(Duration.ofMillis(ReaderContinuationController.WHEEL_QUIET_MS))

    /** One notch of a mouse wheel over a corner of the screen, timed now. */
    private fun wheel() {
        val now = SystemClock.uptimeMillis()
        val coords = MotionEvent.PointerCoords().apply {
            x = SCRIM_X
            y = SCRIM_Y
            setAxisValue(MotionEvent.AXIS_VSCROLL, -1f)
        }
        val props = MotionEvent.PointerProperties().apply { toolType = MotionEvent.TOOL_TYPE_MOUSE }
        dispatch(
            MotionEvent.obtain(
                now, now, MotionEvent.ACTION_SCROLL, 1, arrayOf(props), arrayOf(coords),
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_MOUSE, 0,
            ),
        )
    }

    private fun touch(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(now, now, action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            dispatch(event)
        }
    }

    private fun key(keyCode: Int) {
        val now = SystemClock.uptimeMillis()
        for (action in intArrayOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            dispatch(
                KeyEvent(now, now, action, keyCode, 0, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD),
            )
        }
    }

    /** Through ViewRootImpl's input stages, as the system delivers events. */
    private fun dispatch(event: InputEvent) {
        ReflectionHelpers.callInstanceMethod<Unit>(
            viewRoot(), "dispatchInputEvent", ClassParameter.from(InputEvent::class.java, event),
        )
        idle()
        host.countPageTurn()
    }

    private fun viewRoot(): Any = ReflectionHelpers.callInstanceMethod(host.window.decorView, "getViewRootImpl")

    private fun idle() = shadowOf(Looper.getMainLooper()).idle()

    private fun archive(arcid: String = ARCID) = testArchive(
        arcid = arcid,
        title = "t",
        pagecount = 3,
        filename = "f",
        serverProfileId = 3L,
    )

    private companion object {
        // A corner: outside the centred card, on the page or the scrim.
        const val SCRIM_X = 10f
        const val SCRIM_Y = 10f
        const val ARCID = "0123456789abcdef0123456789abcdef01234567"
        const val NEXT_ARCID = "1123456789abcdef0123456789abcdef01234567"
    }
}
