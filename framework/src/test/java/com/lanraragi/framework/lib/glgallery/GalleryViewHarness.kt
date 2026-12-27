package com.lanraragi.framework.lib.glgallery

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.drawable.BitmapDrawable
import com.lanraragi.framework.lib.glview.util.GalleryUtils
import com.lanraragi.framework.lib.glview.view.AnimationTime
import com.lanraragi.framework.lib.glview.view.GLRoot
import com.lanraragi.framework.lib.glview.view.GLView
import com.lanraragi.framework.lib.image.Image
import org.junit.rules.ExternalResource
import org.robolectric.RuntimeEnvironment
import org.robolectric.shadows.ShadowSystemClock
import java.lang.reflect.Proxy
import java.time.Duration

/**
 * Makes the test thread the render thread for one test and leaves no live
 * render thread behind (it becomes a thread that has ended), so that the next
 * test class in the sandbox does not inherit it. [GalleryViewHarness] refuses
 * to be built without it.
 */
class RenderThreadRule : ExternalResource() {
    override fun before() {
        GalleryUtils.setRenderThread()
        active = true
    }

    override fun after() {
        active = false
        Thread { GalleryUtils.setRenderThread() }.apply { start(); join() }
    }

    internal companion object {
        @Volatile
        var active = false
    }
}

/**
 * A [GalleryView] a JVM test can drive without GL: the test thread plays both
 * the UI thread and the render thread, and every frame goes to a [NoOpCanvas].
 * Calls on the view are posted, as in the app; they run in the next [render].
 */
internal class GalleryViewHarness(
    layoutMode: Int,
    startPage: Int = 0,
    adapter: GalleryView.Adapter = FakeGalleryAdapter(),
    listener: GalleryView.Listener? = null,
    configure: GalleryView.Builder.() -> Unit = {},
) {
    val canvas = NoOpCanvas()
    val view: GalleryView

    init {
        check(RenderThreadRule.active) { "the test class needs @get:Rule val renderThread = RenderThreadRule()" }
        view = GalleryView.Builder(RuntimeEnvironment.getApplication(), adapter)
            .setListener(listener)
            .setLayoutMode(layoutMode)
            .setStartPage(startPage)
            .apply(configure)
            .build()
    }

    /** Attaches the layout manager, as the first frame on a GL root does. */
    fun attach() = view.onAttachToRootInternal()

    /** [attach], then the first frame at [width] x [height]. */
    fun attach(width: Int, height: Int) {
        attach()
        resize(width, height)
    }

    /** Measures and lays the view out; no frame. */
    fun layOut(width: Int, height: Int) {
        view.measure(
            GLView.MeasureSpec.makeMeasureSpec(width, GLView.MeasureSpec.EXACTLY),
            GLView.MeasureSpec.makeMeasureSpec(height, GLView.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, width, height)
    }

    /** [layOut], then one frame. */
    fun resize(width: Int, height: Int) {
        layOut(width, height)
        render()
    }

    /** One frame: runs the posted calls, fills, and reports to the listener. */
    fun render() = view.render(canvas)

    inline fun render(block: () -> Unit) {
        block()
        render()
    }

    /** Runs a running animation to its end on the Robolectric clock. */
    fun settle(frames: Int = SETTLE_FRAMES, frameMs: Long = SETTLE_FRAME_MS) {
        repeat(frames) {
            AnimationTime.update()
            render()
            ShadowSystemClock.advanceBy(Duration.ofMillis(frameMs))
        }
        AnimationTime.update()
        render()
    }

    companion object {
        const val SETTLE_FRAMES = 4
        const val SETTLE_FRAME_MS = 500L
    }
}

/** [pageCount] pages that never load; remembers which page views are bound. */
internal open class FakeGalleryAdapter(private val pageCount: Int = DEFAULT_SIZE) : GalleryView.Adapter() {

    /** Off in allocation tests: the maps allocate a node per bind. */
    var record = true

    /** The page views bound now, with their page. */
    val bound = mutableMapOf<GalleryPageView, Int>()

    /** How many times each page was bound. */
    val binds = mutableMapOf<Int, Int>()

    override fun onBind(view: GalleryPageView, index: Int) {
        if (!record) return
        bound[view] = index
        binds[index] = (binds[index] ?: 0) + 1
    }

    override fun onUnbind(view: GalleryPageView, index: Int) {
        if (record) bound -= view
    }

    override fun getError(): String? = null

    override fun size(): Int = pageCount

    companion object {
        const val DEFAULT_SIZE = 40
    }
}

/** Keeps the last report of each kind; fields only, so allocation tests can use it. */
internal open class RecordingGalleryListener : GalleryView.Listener {
    var currentIndex = GalleryPageView.INVALID_INDEX
    var spreadFirst = -1
    var spreadLast = -1
    var longPressed = GalleryPageView.INVALID_INDEX
    var longPressShown: PageShown? = null
    var tappedError = GalleryPageView.INVALID_INDEX
    var menuTaps = 0
    var sliderTaps = 0
    var transferDone = 0

    override fun onUpdateCurrentIndex(index: Int) {
        currentIndex = index
    }

    override fun onUpdateCurrentSpread(first: Int, last: Int) {
        spreadFirst = first
        spreadLast = last
    }

    override fun onTapSliderArea() {
        sliderTaps++
    }

    override fun onTapMenuArea() {
        menuTaps++
    }

    override fun onTapErrorText(index: Int) {
        tappedError = index
    }

    override fun onLongPressPage(index: Int, shown: PageShown?) {
        longPressed = index
        longPressShown = shown
    }

    override fun onPageTransformsChanged() = Unit

    override fun onAutoTransferDone() {
        transferDone++
    }
}

/** [pageCount] pages; a test publishes their images itself. */
internal open class StubGalleryProvider(
    private val pageCount: Int,
    cacheMaxBytes: Int = 1 shl 26,
) : GalleryProvider(cacheMaxBytes) {

    /** Pages asked for with no usable image in the cache, in order. */
    val requested = mutableListOf<Int>()

    override fun size(): Int = pageCount

    override fun onRequest(index: Int) {
        requested += index
    }

    override fun onForceRequest(index: Int) = Unit

    override fun onCancelRequest(index: Int) = Unit

    override fun getError(): String? = null
}

/** A GLRoot whose idle listeners run at once on the calling thread; its other calls do nothing. */
internal fun immediateGlRoot(): GLRoot =
    Proxy.newProxyInstance(GLRoot::class.java.classLoader, arrayOf(GLRoot::class.java)) { _, method, args ->
        if (method.name == "addOnGLIdleListener") {
            (args!![0] as GLRoot.OnGLIdleListener).onGLIdle(null, false)
        }
        null
    } as GLRoot

/** A decoded [width] x [height] page image (ARGB_8888: four bytes a pixel). */
internal fun pageImage(width: Int, height: Int): Image {
    val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    return Image.decode(BitmapDrawable(Resources.getSystem(), bitmap), hardware = false)
        ?: throw AssertionError("no image decoded")
}

/** GLRoot that keeps idle listeners until [runIdle], like a render thread that has not run yet. */
internal class QueuedGlRoot {
    val queued = mutableListOf<GLRoot.OnGLIdleListener>()
    val root: GLRoot = Proxy.newProxyInstance(GLRoot::class.java.classLoader, arrayOf(GLRoot::class.java)) { _, method, args ->
        if (method.name == "addOnGLIdleListener") queued += args!![0] as GLRoot.OnGLIdleListener
        null
    } as GLRoot

    fun runIdle() {
        val now = queued.toList()
        queued.clear()
        now.forEach { it.onGLIdle(null, false) }
    }
}
