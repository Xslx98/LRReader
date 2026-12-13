package com.lanraragi.framework.lib.glgallery

import android.graphics.RectF
import com.lanraragi.framework.util.minAllocatedBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A page shown turned: rects of the page as shown map back to the texture as
 * decoded. A 30x40 texture (a sideways spread) turned a quarter shows as 40x30.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class PageRotationTest {

    private val out = RectF()

    @Test
    fun `angles normalise to the four quarter turns`() {
        assertEquals(0, PageRotation.normalize(0))
        assertEquals(90, PageRotation.normalize(90))
        assertEquals(270, PageRotation.normalize(-90))
        assertEquals(0, PageRotation.normalize(360))
        assertEquals(180, PageRotation.normalize(540))
        assertEquals(0, PageRotation.normalize(45))
    }

    @Test
    fun `a quarter turn swaps width and height`() {
        assertTrue(PageRotation.isQuarter(90))
        assertTrue(PageRotation.isQuarter(270))
        assertFalse(PageRotation.isQuarter(0))
        assertFalse(PageRotation.isQuarter(180))
        assertEquals(40, PageRotation.shownWidth(W, H, 270))
        assertEquals(30, PageRotation.shownHeight(W, H, 270))
        assertEquals(30, PageRotation.shownWidth(W, H, 180))
    }

    @Test
    fun `unturned maps to itself`() {
        PageRotation.toTexture(out, 1f, 2f, 3f, 4f, W, H, 0)
        assertEquals(RectF(1f, 2f, 3f, 4f), out)
    }

    @Test
    fun `counter-clockwise turn shows the texture's right edge at the top`() {
        // Shown 40x30. Its top-left texel (0, 0) is the texture's top-right
        // corner (u = 29, v = 0); its first (left) half, x 0..20, is the
        // texture's top rows, v 0..20.
        PageRotation.toTexture(out, 0f, 0f, 1f, 1f, W, H, 270)
        assertEquals(RectF(29f, 0f, 30f, 1f), out)
        PageRotation.toTexture(out, 0f, 0f, 20f, 30f, W, H, 270)
        assertEquals(RectF(0f, 0f, 30f, 20f), out)
        PageRotation.toTexture(out, 20f, 0f, 40f, 30f, W, H, 270)
        assertEquals(RectF(0f, 20f, 30f, 40f), out)
    }

    @Test
    fun `clockwise turn shows the texture's left edge at the top`() {
        // Shown 40x30. Its top-left texel is the texture's bottom-left
        // (u = 0, v = 39); its left half is the texture's bottom rows.
        PageRotation.toTexture(out, 0f, 0f, 1f, 1f, W, H, 90)
        assertEquals(RectF(0f, 39f, 1f, 40f), out)
        PageRotation.toTexture(out, 0f, 0f, 20f, 30f, W, H, 90)
        assertEquals(RectF(0f, 20f, 30f, 40f), out)
    }

    @Test
    fun `half turn mirrors both axes`() {
        PageRotation.toTexture(out, 0f, 0f, 10f, 5f, W, H, 180)
        assertEquals(RectF(20f, 35f, 30f, 40f), out)
    }

    @Test
    fun `a quarter turn back and forth is the identity`() {
        // Turned clockwise and then counter-clockwise by the shown size: the same texels.
        PageRotation.toTexture(out, 3f, 5f, 17f, 11f, W, H, 270)
        // out is a rect of the 30x40 texture; read it as a rect of the page
        // turned clockwise (shown 40x30), and map that to a 40x30 "texture".
        val back = RectF()
        PageRotation.toTexture(back, out.left, out.top, out.right, out.bottom, H, W, 90)
        assertEquals(RectF(3f, 5f, 17f, 11f), back)
    }

    @Test
    fun `an empty rect stays empty`() {
        PageRotation.toTexture(out, 5f, 5f, 5f, 9f, W, H, 270)
        assertTrue(out.isEmpty)
    }

    @Test
    fun `mapping allocates nothing`() {
        val bytes = minAllocatedBytes(5) {
            repeat(1000) {
                PageRotation.toTexture(out, 0f, 0f, 20f, 30f, W, H, 270)
                PageRotation.toTexture(out, W, H, 90)
            }
        }
        assertEquals(0L, bytes)
    }

    private companion object {
        const val W = 30
        const val H = 40
    }
}
