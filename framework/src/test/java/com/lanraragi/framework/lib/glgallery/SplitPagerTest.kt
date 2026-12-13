package com.lanraragi.framework.lib.glgallery

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.util.GalleryUtils
import com.lanraragi.framework.lib.glview.view.AnimationTime
import com.lanraragi.framework.lib.glview.view.GLRootView
import com.lanraragi.framework.lib.glview.view.GLView
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.framework.util.minAllocatedBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSystemClock
import java.nio.ByteBuffer
import java.time.Duration
import java.util.Base64

/**
 * Wide pages read as two halves in portrait, as the reader sees them, in both
 * reading directions: which turn each key, tap or jump reaches, which side a
 * half is, the end of the book, pages found wide on screen, rotation, the
 * reader's "show whole page", and the two page views of one page sharing one
 * image and one request. Indices stay the book's pages throughout.
 */
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SplitPagerTest(private val layoutMode: Int) {

    private class TestProvider : GalleryProvider(cacheMaxBytes = 1 shl 20) {
        // Counts per page; arrays, as the allocation test runs through them.
        val requests = IntArray(SIZE)
        val cancels = IntArray(SIZE)
        override fun size(): Int = SIZE
        override fun onRequest(index: Int) {
            requests[index]++
        }
        override fun onForceRequest(index: Int) = Unit
        override fun onCancelRequest(index: Int) {
            cancels[index]++
        }
        override fun getError(): String? = null

        fun learn(index: Int, width: Int, height: Int) = recordPageBounds(index, width, height)

        fun remap() = forgetPageAspects()
    }

    private class RecordingListener : GalleryView.Listener {
        var index = GalleryPageView.INVALID_INDEX
        var half = GalleryView.HALF_WHOLE
        var splitIndex = GalleryPageView.INVALID_INDEX
        var splitReports = 0
        var longPressed = GalleryPageView.INVALID_INDEX
        var shown: PageShown? = null
        var transferDone = 0
        // Off by default: "half turns allocate nothing" counts this listener's allocations too.
        var recordEvents = false
        val events = mutableListOf<String>()
        override fun onUpdateCurrentIndex(index: Int) {
            this.index = index
            if (recordEvents) events += "index($index)"
        }
        override fun onUpdateCurrentSplit(index: Int, half: Int) {
            this.half = half
            splitIndex = index
            splitReports++
            if (recordEvents) events += "split($index, $half)"
        }
        override fun onJumpLanded(first: Int, last: Int, token: Int) {
            if (recordEvents) events += "landed($first)"
        }
        override fun onUpdateCurrentSpread(first: Int, last: Int) {
            if (recordEvents) events += "spread($first-$last)"
        }
        override fun onTapSliderArea() {}
        override fun onTapMenuArea() {}
        override fun onTapErrorText(index: Int) {}
        override fun onLongPressPage(index: Int, shown: PageShown?) {
            longPressed = index
            this.shown = shown
        }
        override fun onPageTransformsChanged() {}
        override fun onAutoTransferDone() {
            transferDone++
        }
    }

    // The provider learns a page animated only from a decode; the test says it.
    private class TestAdapter(root: GLRootView, provider: GalleryProvider) : SimpleAdapter(root, provider) {
        val animatedPages = mutableSetOf<Int>()
        override fun isAnimatedPage(index: Int): Boolean = index in animatedPages || super.isAnimatedPage(index)
    }

    private val canvas = NoOpCanvas()
    private val provider = TestProvider()
    private val listener = RecordingListener()
    private lateinit var adapter: TestAdapter
    private lateinit var view: GalleryView

    private val rtl get() = layoutMode == GalleryView.LAYOUT_RIGHT_TO_LEFT

    @Before
    fun setUp() {
        // The test thread plays both the UI thread and the GL render thread.
        GalleryUtils.setRenderThread()
        for (p in WIDE_PAGES) provider.learn(p, WIDE_W, WIDE_H)
        val app = RuntimeEnvironment.getApplication()
        adapter = TestAdapter(GLRootView(app), provider)
        view = GalleryView.Builder(app, adapter)
            .setListener(listener)
            .setLayoutMode(layoutMode)
            .setStartPage(START)
            .build()
        view.setSplitMode(GalleryView.SPLIT_PORTRAIT)
        view.onAttachToRootInternal()
        resize(WIDTH, HEIGHT)
    }

    private fun resize(width: Int, height: Int) {
        view.measure(
            GLView.MeasureSpec.makeMeasureSpec(width, GLView.MeasureSpec.EXACTLY),
            GLView.MeasureSpec.makeMeasureSpec(height, GLView.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, width, height)
        view.render(canvas)
    }

    /** What the reader is on: "page", or "page.half" for a half. */
    private fun shown(): String {
        val half = listener.half
        return if (half == GalleryView.HALF_WHOLE) "${listener.index}" else "${listener.index}.$half"
    }

    private inline fun render(block: () -> Unit) {
        block()
        view.render(canvas)
    }

    private fun keyNext() = render { if (rtl) view.pageLeft() else view.pageRight() }

    private fun keyPrevious() = render { if (rtl) view.pageRight() else view.pageLeft() }

    private fun tapNext() = render { view.onSingleTapConfirmed(if (rtl) LEFT_ZONE_X else RIGHT_ZONE_X, HEIGHT * 0.75f) }

    private fun tapPrevious() = render { view.onSingleTapConfirmed(if (rtl) RIGHT_ZONE_X else LEFT_ZONE_X, HEIGHT * 0.75f) }

    private fun jump(page: Int) = render { view.jumpToPage(page, 1) }

    private fun image(width: Int = IMAGE_W, height: Int = IMAGE_H): ImageWrapper {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        return ImageWrapper(Image.decode(BitmapDrawable(Resources.getSystem(), bitmap), hardware = false)!!)
    }

    private fun deliver(page: Int, image: ImageWrapper = image()): ImageWrapper {
        adapter.onPageSucceed(page, image)
        // A new texture asks for layout; GLRoot runs that pass on a device.
        resize(WIDTH, HEIGHT)
        // Without a GLRoot no child is drawn, so the fit onRender applies
        // lazily is applied here, through the view's own scale settings.
        var occurrence = 0
        while (true) {
            val pageView = view.findPageByIndex(page, occurrence++) ?: break
            pageView.imageView.getMaxDx()
        }
        return image
    }

    // A two-frame GIF: Image.animated, never cached, one texture at a time.
    private fun animatedImage(): ImageWrapper {
        val bytes = Base64.getDecoder().decode(ANIMATED_GIF)
        val drawable = ImageDecoder.decodeDrawable(ImageDecoder.createSource(ByteBuffer.wrap(bytes)))
        val image = Image.decode(drawable, hardware = false)!!
        assertTrue("the test image is animated", image.animated)
        return ImageWrapper(image)
    }

    /** The page view of the current slot (delivered to first). */
    private fun currentView(page: Int): GalleryPageView = view.findPageByIndex(page, 0)!!

    @Test
    fun `keys and tap zones walk a wide page half by half`() {
        assertEquals("2", shown())
        keyNext()
        assertEquals("3.1", shown())
        tapNext()
        assertEquals("3.2", shown())
        keyNext()
        assertEquals("4.1", shown())
        keyNext()
        keyNext()
        assertEquals("5", shown())

        keyPrevious()
        assertEquals("back onto the second half", "4.2", shown())
        tapPrevious()
        keyPrevious()
        assertEquals("3.2", shown())
        assertEquals("a half turn keeps the page", 3, listener.index)
    }

    @Test
    fun `a page's half is reported before the page, so it is never told whole first`() {
        listener.recordEvents = true
        keyNext()
        assertEquals(listOf("split(3, 1)", "index(3)"), listener.events)

        listener.events.clear()
        keyNext()
        assertEquals("a half turn reports the half alone", listOf("split(3, 2)"), listener.events)

        listener.events.clear()
        keyNext()
        assertEquals("split page to split page", listOf("split(4, 1)", "index(4)"), listener.events)

        keyNext()
        listener.events.clear()
        keyNext()
        assertEquals("a whole page clears the half first", listOf("split(5, 0)", "index(5)"), listener.events)

        listener.events.clear()
        jump(3)
        assertEquals(listOf("landed(3)", "split(3, 1)", "index(3)"), listener.events)
    }

    @Test
    fun `the first half is the one on the reading side`() {
        jump(3)
        deliver(3)
        val half = RectF()
        assertTrue(currentView(3).imageView.getImageRect(half))
        val full = RectF(half)
        currentView(3).imageView.projectToFullImage(full)

        assertEquals("a half spans the screen's width", WIDTH.toFloat(), half.width(), 1f)
        assertEquals("the page is twice as wide", 2 * half.width(), full.width(), 1f)
        // Right to left the first half is the right one: the page reaches out to the left.
        if (rtl) assertEquals(half.left - half.width(), full.left, 1f) else assertEquals(half.left, full.left, 1f)
    }

    @Test
    fun `the book ends after the last page's second half`() {
        jump(SIZE - 1)
        assertEquals("${SIZE - 1}.1", shown())
        assertFalse(view.isReachEnd)
        keyNext()
        assertEquals("${SIZE - 1}.2", shown())
        assertTrue(view.isReachEnd)
        assertEquals(0, listener.transferDone)

        keyNext()
        assertEquals("${SIZE - 1}.2", shown())
        assertEquals("transfer end", 1, listener.transferDone)
    }

    @Test
    fun `a restore of the page on screen keeps the half, a jump lands on the first`() {
        jump(3)
        keyNext()
        assertEquals("3.2", shown())

        render { view.setCurrentPage(3) }
        assertEquals("3.2", shown())

        jump(3)
        assertEquals("3.1", shown())
        jump(6)
        assertEquals("6", shown())
    }

    @Test
    fun `the slider lands on the page it names, never on a half of the one shown`() {
        jump(3)
        render { view.setCurrentPage(4) }
        assertEquals("4.1", shown())
        assertEquals("the split report names the new page", 4, listener.splitIndex)
        render { view.setCurrentPage(3) }
        assertEquals("3.1", shown())
        assertEquals(3, listener.splitIndex)
    }

    @Test
    fun `landscape shows the page whole, portrait splits it again`() {
        jump(3)
        keyNext()
        resize(HEIGHT, WIDTH)
        assertEquals("3", shown())
        assertFalse(currentView(3).imageView.isCropped)
        assertNull("one view per page", view.findPageByIndex(3, 1))

        resize(WIDTH, HEIGHT)
        assertEquals("rotation lands on the first half", "3.1", shown())
    }

    @Test
    fun `spreads in landscape win over halves, and halves come back in portrait`() {
        render { view.setSpreadMode(GalleryView.SPREAD_LANDSCAPE) }
        jump(5)
        resize(HEIGHT, WIDTH)
        // Spreads: 5-6 (cover alone, then 1-2, 3 and 4 wide alone, 5-6).
        assertEquals("5", shown())
        assertEquals("a spread, not a half", 6, view.findPageByIndex(6)?.index)
        keyNext()
        assertEquals("a whole spread turned", "7", shown())
        keyPrevious()
        keyPrevious()
        assertEquals("the wide page alone, whole", "4", shown())
        assertFalse(currentView(4).imageView.isCropped)

        resize(WIDTH, HEIGHT)
        assertEquals("4.1", shown())
        keyNext()
        assertEquals("4.2", shown())
    }

    @Test
    fun `with spreads, the spread comes before the index and a rotation reports the half alone`() {
        render { view.setSpreadMode(GalleryView.SPREAD_LANDSCAPE) }
        jump(5)
        resize(HEIGHT, WIDTH)
        listener.recordEvents = true
        keyNext()
        assertEquals("a spread turn", listOf("spread(7-8)", "index(7)"), listener.events)

        jump(4)
        listener.events.clear()
        resize(WIDTH, HEIGHT)
        assertEquals("the wide page alone, split by a rotation", listOf("split(4, 1)"), listener.events)

        listener.events.clear()
        resize(HEIGHT, WIDTH)
        assertEquals("landscape shows it whole again", listOf("split(4, 0)"), listener.events)
        listener.events.clear()
        keyNext()
        assertEquals("to the spread after it", listOf("spread(5-6)", "index(5)"), listener.events)
    }

    @Test
    fun `a key turn during a drag reads a neighbour found wide meanwhile from its first half`() {
        jump(5)
        val forward = if (rtl) -1f else 1f
        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        render { view.onScroll(forward * 100f, 0f, forward * 100f, 0f, WIDTH / 2f, HEIGHT / 2f) }
        provider.learn(6, WIDE_W, WIDE_H)
        render { view.onPageAspectKnown(6) }

        keyNext()
        assertEquals("6.1", shown())
        keyNext()
        assertEquals("6.2", shown())
    }

    @Test
    fun `a page found wide on screen shows the half the reader came from`() {
        jump(6)
        assertEquals("6", shown())
        provider.learn(6, WIDE_W, WIDE_H)
        render { view.onPageAspectKnown(6) }
        assertEquals("6.1", shown())
        keyNext()
        assertEquals("the neighbour was re-planned as the second half", "6.2", shown())

        jump(8)
        keyPrevious()
        assertEquals("7", shown())
        provider.learn(7, WIDE_W, WIDE_H)
        render { view.onPageAspectKnown(7) }
        assertEquals("7.2", shown())
        keyPrevious()
        assertEquals("7.1", shown())
    }

    // The drag carries on to page 6, which only then shows its first half.
    @Test
    fun `a neighbour found wide during a drag changes only once the pages are at rest`() {
        jump(5)
        val forward = if (rtl) -1f else 1f
        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        render { view.onScroll(forward * 300f, 0f, forward * 300f, 0f, WIDTH / 2f, HEIGHT / 2f) }
        render { view.onScroll(forward * 1f, 0f, forward * 301f, 0f, WIDTH / 2f, HEIGHT / 2f) }

        provider.learn(6, WIDE_W, WIDE_H)
        render { view.onPageAspectKnown(6) }
        assertFalse("page 6 stays whole under the finger", view.findPageByIndex(6, 0)!!.imageView.isCropped)

        view.onUp()
        settle()
        assertEquals("6.1", shown())
        assertTrue(view.findPageByIndex(6, 0)!!.imageView.isCropped)
        keyNext()
        assertEquals("the next turn was re-planned too", "6.2", shown())
    }

    // The decode of a wide page lands mid-drag and finds it animated: only the
    // half the drag left gets the image (one texture). Settled on the other
    // half, the page shows whole there, and asks again for its image rather
    // than wait for one that went to the half now dropped.
    @Test
    fun `an animated page found mid-drag still gets its image on the half the drag lands on`() {
        jump(3)
        assertEquals("3.1", shown())
        val forward = if (rtl) -1f else 1f
        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        render { view.onScroll(forward * 300f, 0f, forward * 300f, 0f, WIDTH / 2f, HEIGHT / 2f) }
        render { view.onScroll(forward * 300f, 0f, forward * 600f, 0f, WIDTH / 2f, HEIGHT / 2f) }

        val requests = provider.requests[3]
        adapter.animatedPages += 3
        deliver(3, animatedImage())
        render { view.onPageAspectKnown(3) }

        view.onUp()
        settle()
        assertEquals("shown whole once found animated", "3", shown())
        assertTrue(
            "the page is asked for again, or shows its image",
            currentView(3).isLoaded || provider.requests[3] > requests,
        )
    }

    private fun settle() {
        repeat(SETTLE_FRAMES) {
            AnimationTime.update()
            view.render(canvas)
            ShadowSystemClock.advanceBy(Duration.ofMillis(SETTLE_FRAME_MS))
        }
        AnimationTime.update()
        view.render(canvas)
    }

    @Test
    fun `stamps see the whole page, clipped to the half on screen`() {
        jump(3)
        deliver(3)
        view.setPageTransformCollectionEnabled(true)
        view.render(canvas)

        // The 200x300 half fits the width at 5x: 1000x1500, centred.
        val onScreen = view.pageTransforms.single { it.clip?.left == 0f }
        assertEquals(3, onScreen.index)
        assertEquals(RectF(0f, 250f, WIDTH.toFloat(), 1750f), onScreen.clip)
        val page = if (rtl) RectF(-WIDTH.toFloat(), 250f, WIDTH.toFloat(), 1750f) else RectF(0f, 250f, 2f * WIDTH, 1750f)
        assertEquals("the whole page, reaching off screen on the other half's side", page, onScreen.imageRect)
    }

    @Test
    fun `the reader can show a wide page whole and split it again`() {
        jump(3)
        render { view.togglePageSplit(3) }
        assertEquals("3", shown())
        deliver(3)
        render { view.onLongPress(WIDTH / 2f, HEIGHT / 2f) }
        assertEquals(PageShown.SPLIT_UNSPLIT, listener.shown?.split)
        keyNext()
        assertEquals("4.1", shown())

        render { view.togglePageSplit(3) }
        assertEquals("3.1", shown())
        // The landing rebinds the page; this test's images bypass the provider's cache.
        deliver(3)
        render { view.onLongPress(WIDTH / 2f, HEIGHT / 2f) }
        assertEquals(PageShown.SPLIT_HALF, listener.shown?.split)
    }

    @Test
    fun `a data change keeps the pages shown whole, a remap forgets them`() {
        jump(3)
        render { view.togglePageSplit(3) }
        assertEquals("3", shown())

        // The provider keeps the choice: a tank fires data changes as it opens.
        render { adapter.onDataChanged() }
        assertEquals("3", shown())

        // A tank remap: page 3 may be another page now.
        provider.remap()
        for (p in WIDE_PAGES) provider.learn(p, WIDE_W, WIDE_H)
        render { adapter.onDataChanged() }
        assertEquals("3.1", shown())
    }

    // -- sideways spreads straightened (plan-straighten-sideways-spreads-2026-12) --

    /** Page [page] is a spread stored sideways: the book's wide pages turned. */
    private fun learnSideways(page: Int) = provider.learn(page, WIDE_H, WIDE_W)

    private fun rotationOf(page: Int, occurrence: Int = 0): Int =
        view.findPageByIndex(page, occurrence)!!.imageView.pageRotation

    @Test
    fun `a spread stored sideways is turned upright and read as two halves`() {
        provider.setStraightenSideways(true)
        learnSideways(6)
        jump(5)
        keyNext()
        assertEquals("6.1", shown())
        assertEquals(PageRotation.ROTATION_270, rotationOf(6))
        assertEquals("both halves turn", PageRotation.ROTATION_270, rotationOf(6, 1))
        keyNext()
        assertEquals("6.2", shown())
        keyNext()
        assertEquals("7", shown())
        assertEquals(PageRotation.ROTATION_0, rotationOf(7))
        keyPrevious()
        assertEquals("6.2", shown())
    }

    @Test
    fun `without straightening a sideways spread stays a whole portrait page`() {
        learnSideways(6)
        jump(6)
        assertEquals("6", shown())
        assertEquals(PageRotation.ROTATION_0, rotationOf(6))
        render { view.rotatePage(6, PageRotation.ROTATION_90) }
        assertEquals("pages do not turn", PageRotation.ROTATION_0, rotationOf(6))
    }

    @Test
    fun `landscape shows a sideways spread as stored, portrait turns it again`() {
        provider.setStraightenSideways(true)
        learnSideways(6)
        jump(6)
        resize(HEIGHT, WIDTH)
        assertEquals("6", shown())
        assertEquals(PageRotation.ROTATION_0, rotationOf(6))
        resize(WIDTH, HEIGHT)
        assertEquals("6.1", shown())
        assertEquals(PageRotation.ROTATION_270, rotationOf(6))
    }

    @Test
    fun `the reader turns a page from how it is shown`() {
        provider.setStraightenSideways(true)
        learnSideways(6)
        jump(6)
        // Clockwise from 270: sideways as stored, a whole portrait page.
        render { view.rotatePage(6, PageRotation.ROTATION_90) }
        assertEquals("6", shown())
        assertEquals(PageRotation.ROTATION_0, rotationOf(6))
        // Again: upright the other way, split.
        render { view.rotatePage(6, PageRotation.ROTATION_90) }
        assertEquals("6.1", shown())
        assertEquals(PageRotation.ROTATION_90, rotationOf(6))

        // An upright wide page turned a quarter is a tall page: whole.
        jump(3)
        render { view.rotatePage(3, -PageRotation.ROTATION_90) }
        assertEquals("3", shown())
        assertEquals(PageRotation.ROTATION_270, rotationOf(3))
    }

    @Test
    fun `showing a turned page whole keeps its turn`() {
        provider.setStraightenSideways(true)
        learnSideways(6)
        jump(6)
        render { view.togglePageSplit(6) }
        assertEquals("6", shown())
        assertEquals(PageRotation.ROTATION_270, rotationOf(6))
        render { view.togglePageSplit(6) }
        assertEquals("6.1", shown())
    }

    @Test
    fun `a page found sideways on screen is turned and bound again`() {
        provider.setStraightenSideways(true)
        // A size no wide page of the book matches yet.
        provider.learn(6, 2000, 2800)
        jump(6)
        assertEquals("6", shown())
        assertEquals(PageRotation.ROTATION_0, rotationOf(6))
        val requests = provider.requests[6]

        provider.learn(7, 2800, 2000)
        provider.learn(8, 2800, 2000)
        render { view.onPageSizesChanged() }
        assertEquals("6.1", shown())
        assertEquals(PageRotation.ROTATION_270, rotationOf(6))
        assertTrue("asked again, for a decode at its turn", provider.requests[6] > requests)
        keyNext()
        assertEquals("the next turn was re-planned too", "6.2", shown())
    }

    @Test
    fun `a page found sideways during a drag turns only once the pages are at rest`() {
        provider.setStraightenSideways(true)
        provider.learn(6, 2000, 2800)
        jump(6)
        val forward = if (rtl) -1f else 1f
        view.onDown(WIDTH / 2f, HEIGHT / 2f)
        // The drag carries on to page 7.
        render { view.onScroll(forward * 50f, 0f, forward * 50f, 0f, WIDTH / 2f, HEIGHT / 2f) }

        provider.learn(7, 2800, 2000)
        provider.learn(8, 2800, 2000)
        render { view.onPageSizesChanged() }
        assertEquals("unturned under the finger", PageRotation.ROTATION_0, rotationOf(6))

        view.onUp()
        settle()
        assertEquals("7.1", shown())
        assertEquals("turned once at rest", PageRotation.ROTATION_270, rotationOf(6))
        keyPrevious()
        assertEquals("and re-planned: back lands on its second half", "6.2", shown())
    }

    @Test
    fun `a page found sideways under a still finger turns only once it lifts`() {
        provider.setStraightenSideways(true)
        provider.learn(6, 2000, 2800)
        jump(6)
        val requests = provider.requests[6]
        // A finger down at rest, as at the start of a pinch or a pan.
        render { view.onDown(WIDTH / 2f, HEIGHT / 2f) }

        provider.learn(7, 2800, 2000)
        provider.learn(8, 2800, 2000)
        render { view.onPageSizesChanged() }
        assertEquals("unturned under the finger", PageRotation.ROTATION_0, rotationOf(6))
        assertEquals("not bound again under the finger", requests, provider.requests[6])

        view.onUp()
        settle()
        assertEquals("6.1", shown())
        assertEquals("turned once lifted", PageRotation.ROTATION_270, rotationOf(6))
    }

    @Test
    fun `a long press tells whether the page can turn and its turn`() {
        provider.setStraightenSideways(true)
        learnSideways(6)
        jump(6)
        deliver(6, image(IMAGE_H, IMAGE_W))
        render { view.onLongPress(WIDTH / 2f, HEIGHT / 2f) }
        val shown = listener.shown!!
        assertTrue(shown.canRotate)
        assertEquals(PageRotation.ROTATION_270, shown.rotation)
        assertEquals(PageShown.SPLIT_HALF, shown.split)

        // Landscape: shown as stored, and the menu offers no turn.
        resize(HEIGHT, WIDTH)
        adapter.onPageSucceed(6, image(IMAGE_H, IMAGE_W))
        resize(HEIGHT, WIDTH)
        view.findPageByIndex(6, 0)!!.imageView.getMaxDx()
        render { view.onLongPress(HEIGHT / 2f, WIDTH / 2f) }
        assertFalse("no turn outside split", listener.shown!!.canRotate)
        assertEquals(PageRotation.ROTATION_0, listener.shown!!.rotation)
    }

    @Test
    fun `a long press on a half tells the whole page`() {
        jump(3)
        deliver(3)
        render { view.onLongPress(WIDTH / 2f, HEIGHT / 2f) }

        assertEquals(3, listener.longPressed)
        val shown = listener.shown!!
        assertEquals("the whole page's height over its width", IMAGE_H.toFloat() / IMAGE_W, shown.aspect, 0.01f)
        assertTrue(shown.isWhole)
    }

    @Test
    fun `both halves get the image, and a refresh replaces it in both`() {
        jump(3)
        val first = deliver(3)
        val other = view.findPageByIndex(3, 1)
        assertNotNull("the second half is bound too", other)
        assertSame(first, currentView(3).imageView.imageTexture?.wrapper)
        assertSame(first, other!!.imageView.imageTexture?.wrapper)

        val refreshed = deliver(3)
        assertSame(refreshed, currentView(3).imageView.imageTexture?.wrapper)
        assertSame(refreshed, other.imageView.imageTexture?.wrapper)
    }

    @Test
    fun `a half bound next to its loaded sibling shares its image without a request`() {
        jump(4)
        // Lands on 4.1 with 3.2 before it.
        deliver(3)
        val requests = provider.requests[3]

        keyPrevious()
        assertEquals("3.2", shown())
        val firstHalf = view.findPageByIndex(3, 1)!!
        assertTrue("3.1 shows the image at once", firstHalf.isLoaded)
        assertSame(currentView(3).imageView.imageTexture?.wrapper, firstHalf.imageView.imageTexture?.wrapper)
        assertEquals("no second request", requests, provider.requests[3])
    }

    @Test
    fun `a half leaving keeps the request its sibling waits for`() {
        jump(3)
        val cancels = provider.cancels[3]
        keyPrevious()
        assertEquals("2", shown())
        // 3.2 fell off the end; 3.1 is the next turn and still waits.
        assertEquals(cancels, provider.cancels[3])

        keyPrevious()
        assertEquals("the last view of page 3 left", cancels + 1, provider.cancels[3])
    }

    @Test
    fun `setting split off shows wide pages whole`() {
        jump(3)
        render { view.setSplitMode(GalleryView.SPLIT_OFF) }
        assertEquals("3", shown())
        keyNext()
        assertEquals("4", shown())
    }

    /** Binds nothing it has to draw: SimpleAdapter's page number text allocates on every bind. */
    private class SilentAdapter : GalleryView.Adapter() {
        override fun onBind(view: GalleryPageView, index: Int) = Unit
        override fun onUnbind(view: GalleryPageView, index: Int) = Unit
        override fun getError(): String? = null
        override fun size(): Int = SIZE
        override fun pageAspect(index: Int): Float =
            if (index == 3 || index == 4 || index == SIZE - 1) WIDE_W.toFloat() / WIDE_H else 0.7f
    }

    @Test
    fun `half turns allocate nothing`() {
        view = GalleryView.Builder(RuntimeEnvironment.getApplication(), SilentAdapter())
            .setListener(listener)
            .setLayoutMode(layoutMode)
            .setStartPage(START)
            .build()
        view.setSplitMode(GalleryView.SPLIT_PORTRAIT)
        view.onAttachToRootInternal()
        resize(WIDTH, HEIGHT)
        walk() // warm up: pools, first planner calls
        assertEquals("2", shown())
        val bytes = minAllocatedBytes(RUNS) { repeat(TURNS) { walk() } }
        assertEquals("fewest bytes allocated by $TURNS walks in $RUNS runs", 0L, bytes)
    }

    // 2 -> 3.1 -> 3.2 -> 4.1 -> 4.2 -> 5 and back.
    private fun walk() {
        repeat(5) { keyNext() }
        repeat(5) { keyPrevious() }
    }

    companion object {
        private const val SIZE = 10
        private const val START = 2
        private val WIDE_PAGES = intArrayOf(3, 4, SIZE - 1)
        private const val WIDE_W = 1400
        private const val WIDE_H = 1000
        // Fit never scales up more than 10x: a half must reach the screen's width.
        private const val IMAGE_W = 400
        private const val IMAGE_H = 300
        private const val WIDTH = 1000
        private const val HEIGHT = 2000
        private const val LEFT_ZONE_X = WIDTH / 6f
        private const val RIGHT_ZONE_X = WIDTH / 6f * 5f
        private const val TURNS = 20
        private const val RUNS = 5
        private const val SETTLE_FRAMES = 4
        private const val SETTLE_FRAME_MS = 500L
        private const val ANIMATED_GIF =
            "R0lGODlhKAAeAIEAAP8AAAAAAAAAAAAAACH/C05FVFNDQVBFMi4wAwEAAAAh+QQACgAAACwAAAAAKAAeAAAIOgABCBxIsKDBgwgTKlzIsKHDhxAjSpxIsaLFixgz" +
                "atzIsaPHjyBDihxJsqTJkyhTqlzJsqXLlzAxBgQAIfkEAQoAAQAsAAAAACgAHgCBAAD/AAAAAAAAAAAACDoAAQgcSLCgwYMIEypcyLChw4cQI0qcSLGixYsYM2rc" +
                "yLGjx48gQ4ocSbKkyZMoU6pcybKly5cwMQYEADs="

        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "layoutMode={0}")
        fun modes(): List<Array<Any>> = listOf(
            arrayOf(GalleryView.LAYOUT_RIGHT_TO_LEFT),
            arrayOf(GalleryView.LAYOUT_LEFT_TO_RIGHT),
        )
    }
}
