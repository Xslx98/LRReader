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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.lang.reflect.Proxy

/**
 * A two-page spread stored sideways (a [PAGE_W] x [PAGE_H] texture) shown
 * turned by [ImageView.setPageRotation]: the view lays out, fits, zooms and
 * crops the page as turned, and draws the texture's matching texels under
 * the turn.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageViewRotationTest {

    /** Records the texture rects drawn and the matrix calls around them. */
    private class RecordingCanvas(private val base: GLCanvas = NoOpCanvas()) : GLCanvas by base {
        val sources = mutableListOf<RectF>()
        val targets = mutableListOf<RectF>()
        val rotations = mutableListOf<Float>()
        val translations = mutableListOf<Pair<Float, Float>>()
        var depth = 0
        var maxDepth = 0

        override fun drawTexture(texture: BasicTexture, source: RectF, target: RectF) {
            sources += RectF(source)
            targets += RectF(target)
        }

        override fun rotate(angle: Float, x: Float, y: Float, z: Float) {
            rotations += angle
        }

        override fun translate(x: Float, y: Float) {
            translations += x to y
        }

        override fun save(saveFlags: Int) {
            depth++
            maxDepth = maxOf(maxDepth, depth)
        }

        override fun save() = save(GLCanvas.SAVE_FLAG_ALL)

        override fun restore() {
            depth--
        }
    }

    private val view = ImageView()
    private var texture: ImageTexture? = null
    private val rect = RectF()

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

    private fun showPage() {
        val bitmap = Bitmap.createBitmap(PAGE_W, PAGE_H, Bitmap.Config.ARGB_8888)
        val wrapper = ImageWrapper(Image.decode(BitmapDrawable(Resources.getSystem(), bitmap), hardware = false)!!)
        assertTrue(wrapper.obtain())
        val t = ImageTexture(wrapper)
        texture = t
        view.imageTexture = t
        fit()
    }

    private fun fit() = view.setScaleOffset(ImageView.SCALE_FIT, ImageView.START_POSITION_CENTER, 1f)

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
    fun `unturned the sideways page fits as a tall page`() {
        showPage()
        // 30x40 at scale 10/3: 100x133.3, centred.
        assertRect(RectF(0f, 33.33f, 100f, 166.67f), imageRect())
    }

    @Test
    fun `turned a quarter it fits as the wide spread it is`() {
        showPage()
        view.setPageRotation(PageRotation.ROTATION_270)
        fit()
        // Shown 40x30 at scale 2.5: 100x75, centred.
        assertRect(RectF(0f, 62.5f, 100f, 137.5f), imageRect())
        assertEquals(PageRotation.ROTATION_270, view.pageRotation)
    }

    @Test
    fun `a half of the turned page fits the screen as an image of its own`() {
        showPage()
        view.setPageRotation(PageRotation.ROTATION_270)
        view.setHorizontalCrop(0.5f, 1f)
        fit()
        // The 20x30 half at scale 5: 100x150, centred.
        assertRect(RectF(0f, 25f, 100f, 175f), imageRect())
    }

    @Test
    fun `pinch zoom keeps the turned half's aspect`() {
        showPage()
        view.setPageRotation(PageRotation.ROTATION_270)
        view.setHorizontalCrop(0f, 0.5f)
        fit()
        view.scale(W / 2f, H / 2f, 2f)

        val r = imageRect()
        assertEquals("width / height", 20f / 30f, r.width() / r.height(), EPS)
    }

    @Test
    fun `the turned left half draws the texture's top rows under the turn`() {
        showPage()
        val whole = RecordingCanvas()
        view.render(whole)
        val border = whole.sources.single().left

        view.setPageRotation(PageRotation.ROTATION_270)
        view.setHorizontalCrop(0f, 0.5f)
        fit()
        val canvas = RecordingCanvas()
        view.render(canvas)

        // Counter-clockwise, the shown page's left half is the texture's rows 0..20, all 30 columns.
        assertRect(RectF(border, border, border + PAGE_W, border + PAGE_H / 2), canvas.sources.single())
        // Drawn centred on the origin, before the turn: 150 x 100 (the shown 100 x 150, turned back).
        assertRect(RectF(-75f, -50f, 75f, 50f), canvas.targets.single())
        assertEquals(listOf(270f), canvas.rotations)
        assertEquals(listOf(50f to 100f), canvas.translations)
    }

    @Test
    fun `the turned right half draws the texture's bottom rows`() {
        showPage()
        val whole = RecordingCanvas()
        view.render(whole)
        val border = whole.sources.single().left

        view.setPageRotation(PageRotation.ROTATION_270)
        view.setHorizontalCrop(0.5f, 1f)
        fit()
        val canvas = RecordingCanvas()
        view.render(canvas)

        assertRect(RectF(border, border + PAGE_H / 2, border + PAGE_W, border + PAGE_H), canvas.sources.single())
    }

    @Test
    fun `clockwise the left half is the texture's bottom rows`() {
        showPage()
        val whole = RecordingCanvas()
        view.render(whole)
        val border = whole.sources.single().left

        view.setPageRotation(PageRotation.ROTATION_90)
        view.setHorizontalCrop(0f, 0.5f)
        fit()
        val canvas = RecordingCanvas()
        view.render(canvas)

        assertRect(RectF(border, border + PAGE_H / 2, border + PAGE_W, border + PAGE_H), canvas.sources.single())
        assertEquals(listOf(90f), canvas.rotations)
    }

    @Test
    fun `the turn is undone after drawing, so the children are drawn straight`() {
        showPage()
        view.setPageRotation(PageRotation.ROTATION_270)
        fit()
        val canvas = RecordingCanvas()
        view.render(canvas)

        assertEquals("saves and restores balance", 0, canvas.depth)
        assertTrue("the turn was drawn inside a save", canvas.maxDepth >= 1)
    }

    @Test
    fun `an unturned page draws without any matrix change`() {
        showPage()
        val canvas = RecordingCanvas()
        view.render(canvas)

        assertTrue(canvas.rotations.isEmpty())
        assertTrue(canvas.translations.isEmpty())
    }

    @Test
    fun `turning back shows the page as stored again`() {
        showPage()
        view.setPageRotation(PageRotation.ROTATION_270)
        view.setPageRotation(PageRotation.ROTATION_0)
        fit()
        assertRect(RectF(0f, 33.33f, 100f, 166.67f), imageRect())
    }

    @Test
    fun `drawing and panning a turned half allocate no more than an unturned one`() {
        showPage()
        // Both overhang the screen at fit height, so both pan and re-place on
        // every scroll (the test's proxy root costs a few bytes per invalidate
        // either way): the unturned whole page (150 px wide) and the turned
        // half (133 px).
        val straight = panAndDrawBytes(PageRotation.ROTATION_0, 0f)
        val turned = panAndDrawBytes(PageRotation.ROTATION_270, 0.5f)
        assertEquals(straight, turned)
    }

    private fun panAndDrawBytes(rotation: Int, cropLeft: Float): Long {
        view.setPageRotation(rotation)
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
        const val PAGE_W = 30
        const val PAGE_H = 40
        const val EPS = 0.01f
    }
}
