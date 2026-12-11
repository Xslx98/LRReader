package com.lanraragi.framework.lib.glgallery

import android.content.res.Resources
import android.graphics.Bitmap
import android.graphics.RectF
import android.graphics.drawable.BitmapDrawable
import com.lanraragi.framework.lib.glview.glrenderer.BasicTexture
import com.lanraragi.framework.lib.glview.glrenderer.GLCanvas
import com.lanraragi.framework.lib.glview.image.ImageTexture
import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.util.GalleryUtils
import com.lanraragi.framework.lib.glview.view.GLRoot
import com.lanraragi.framework.lib.glview.view.GLView
import com.lanraragi.framework.lib.image.Image
import com.lanraragi.framework.util.minAllocatedBytes
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.lang.reflect.Proxy

/**
 * One half of a split wide page: [ImageView.setHorizontalCrop] makes the view
 * lay out, fit, zoom and draw only the cropped columns, as if they were an
 * image of their own.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageViewCropTest {

    /** Records the texture rects drawn, in tile coordinates, and where they went. */
    private class RecordingCanvas(private val base: GLCanvas = NoOpCanvas()) : GLCanvas by base {
        val sources = mutableListOf<RectF>()
        val targets = mutableListOf<RectF>()
        override fun drawTexture(texture: BasicTexture, source: RectF, target: RectF) {
            sources += RectF(source)
            targets += RectF(target)
        }
    }

    private val view = ImageView()
    private var texture: ImageTexture? = null
    private val rect = RectF()

    /** A root [W] x [H] whose other calls do nothing. */
    private fun root(): GLRoot =
        Proxy.newProxyInstance(GLRoot::class.java.classLoader, arrayOf(GLRoot::class.java)) { _, method, _ ->
            when (method.name) {
                "getWidth" -> W
                "getHeight" -> H
                else -> when (method.returnType) {
                    Int::class.javaPrimitiveType -> 0
                    Boolean::class.javaPrimitiveType -> false
                    else -> null
                }
            }
        } as GLRoot

    @Before
    fun setUp() {
        GalleryUtils.setRenderThread()
        view.attachToRoot(root())
        view.measure(
            GLView.MeasureSpec.makeMeasureSpec(W, GLView.MeasureSpec.EXACTLY),
            GLView.MeasureSpec.makeMeasureSpec(H, GLView.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, W, H)
    }

    @After
    fun tearDown() {
        view.imageTexture = null
        texture?.recycle()
    }

    /** Shows a [PAGE_W] x [PAGE_H] page (two portrait pages side by side) at fit. */
    private fun showPage() {
        val bitmap = Bitmap.createBitmap(PAGE_W, PAGE_H, Bitmap.Config.ARGB_8888)
        val wrapper = ImageWrapper(Image.decode(BitmapDrawable(Resources.getSystem(), bitmap), hardware = false)!!)
        assertTrue(wrapper.obtain())
        val t = ImageTexture(wrapper)
        texture = t
        view.imageTexture = t
        view.setScaleOffset(ImageView.SCALE_FIT, ImageView.START_POSITION_CENTER, 1f)
    }

    private fun imageRect(): RectF {
        assertTrue(view.getImageRect(rect))
        return rect
    }

    private fun assertRect(expected: RectF, actual: RectF) {
        assertEquals("left", expected.left, actual.left, EPS)
        assertEquals("top", expected.top, actual.top, EPS)
        assertEquals("right", expected.right, actual.right, EPS)
        assertEquals("bottom", expected.bottom, actual.bottom, EPS)
    }

    @Test
    fun `uncropped wide page fits the width, a third of the screen tall`() {
        showPage()
        // 40x30 at scale 2.5: 100x75, centred.
        assertRect(RectF(0f, 62.5f, 100f, 137.5f), imageRect())
        assertFalse(view.isCropped)
    }

    @Test
    fun `a half fits the screen as an image of its own`() {
        showPage()
        view.setHorizontalCrop(0.5f, 1f)
        view.setScaleOffset(ImageView.SCALE_FIT, ImageView.START_POSITION_CENTER, 1f)

        // The 20x30 half at scale 5: 100x150, centred.
        assertRect(RectF(0f, 25f, 100f, 175f), imageRect())
        assertTrue(view.isCropped)
    }

    @Test
    fun `fit width and the double-tap steps use the half's width`() {
        showPage()
        view.setHorizontalCrop(0f, 0.5f)
        view.setScaleOffset(ImageView.SCALE_FIT_WIDTH, ImageView.START_POSITION_TOP_LEFT, 1f)
        assertEquals(100f, imageRect().width(), EPS)

        val steps = FloatArray(4)
        view.getScaleDefault(steps)
        assertEquals("fit width step", W / 20f, steps[1], EPS)
    }

    @Test
    fun `pinch zoom keeps the half's aspect`() {
        showPage()
        view.setHorizontalCrop(0.5f, 1f)
        view.setScaleOffset(ImageView.SCALE_FIT, ImageView.START_POSITION_CENTER, 1f)

        view.scale(W / 2f, H / 2f, 2f)

        val r = imageRect()
        assertEquals("width / height", 20f / 30f, r.width() / r.height(), EPS)
        assertEquals(200f, r.width(), EPS)
    }

    @Test
    fun `only the cropped columns are drawn`() {
        showPage()
        val whole = RecordingCanvas()
        view.render(whole)
        // One tile; its source rect starts at the tile border, column 0.
        val border = whole.sources.single().left

        view.setHorizontalCrop(0.5f, 1f)
        val half = RecordingCanvas()
        view.render(half)

        val source = half.sources.single()
        assertEquals("starts at the middle column", border + PAGE_W / 2, source.left, EPS)
        assertEquals("half the columns", PAGE_W / 2f, source.width(), EPS)
        assertRect(RectF(0f, 25f, 100f, 175f), half.targets.single())
    }

    @Test
    fun `the left half draws the left columns`() {
        showPage()
        val whole = RecordingCanvas()
        view.render(whole)
        val border = whole.sources.single().left

        view.setHorizontalCrop(0f, 0.5f)
        val half = RecordingCanvas()
        view.render(half)

        val source = half.sources.single()
        assertEquals(border, source.left, EPS)
        assertEquals(PAGE_W / 2f, source.width(), EPS)
    }

    @Test
    fun `clearing the crop shows the whole page again`() {
        showPage()
        view.setHorizontalCrop(0.5f, 1f)
        view.setHorizontalCrop(0f, 1f)
        view.setScaleOffset(ImageView.SCALE_FIT, ImageView.START_POSITION_CENTER, 1f)

        assertRect(RectF(0f, 62.5f, 100f, 137.5f), imageRect())
        assertFalse(view.isCropped)
    }

    @Test
    fun `fit height and origin size the half, not the page`() {
        showPage()
        view.setHorizontalCrop(0.5f, 1f)
        view.setScaleOffset(ImageView.SCALE_FIT_HEIGHT, ImageView.START_POSITION_CENTER, 1f)
        // The 20x30 half at scale 200/30.
        assertEquals(H.toFloat(), imageRect().height(), EPS)
        assertEquals(20f * H / 30f, imageRect().width(), EPS)

        view.setScaleOffset(ImageView.SCALE_ORIGIN, ImageView.START_POSITION_CENTER, 1f)
        assertRect(RectF(40f, 85f, 60f, 115f), imageRect())
    }

    @Test
    fun `a pan stops at the half's edge and hands the rest back`() {
        showPage()
        view.setHorizontalCrop(0.5f, 1f)
        view.setScaleOffset(ImageView.SCALE_FIT_HEIGHT, ImageView.START_POSITION_CENTER, 1f)
        val width = 20f * H / 30f
        val overhang = width - W
        assertEquals("room to the right", (overhang / 2).toInt(), -view.getMinDx())

        val remain = IntArray(2)
        view.scroll(1000, 0, remain)

        // The half's right edge meets the screen's; the page's other half never shows.
        assertRect(RectF(W - width, 0f, W.toFloat(), H.toFloat()), imageRect())
        assertEquals("the rest goes to the pager", 1000 - overhang / 2, remain[0].toFloat(), 1f)
        assertEquals(0, view.getMinDx())
    }

    @Test
    fun `drawing and panning a half allocate no more than the whole page`() {
        showPage()
        // The test's proxy root costs a few bytes per invalidate either way;
        // the crop must add nothing to that.
        val whole = panAndDrawBytes(0f)
        val half = panAndDrawBytes(0.5f)
        assertEquals(whole, half)
    }

    private fun panAndDrawBytes(cropLeft: Float): Long {
        view.setHorizontalCrop(cropLeft, 1f)
        view.setScaleOffset(ImageView.SCALE_FIT_HEIGHT, ImageView.START_POSITION_CENTER, 1f)
        val canvas = NoOpCanvas()
        val remain = IntArray(2)
        view.render(canvas)
        return minAllocatedBytes(5) {
            repeat(50) {
                view.scroll(3, 0, remain)
                view.render(canvas)
                view.scroll(-3, 0, remain)
                view.render(canvas)
            }
        }
    }

    private companion object {
        const val W = 100
        const val H = 200
        const val PAGE_W = 40
        const val PAGE_H = 30
        const val EPS = 0.01f
    }
}
