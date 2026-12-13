package com.lanraragi.framework.lib.glgallery

import android.graphics.RectF
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * GalleryView publishes page transforms only when they change: a page turned
 * a half turn sits in the same rect, so the turn itself must count.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30])
class PageTransformTest {

    @Test
    fun `the same rect at another turn is another transform`() {
        val rect = RectF(0f, 0f, 1000f, 700f)
        val straight = PageTransform(3, RectF(rect))
        val halfTurn = PageTransform(3, RectF(rect), rotation = PageRotation.ROTATION_180)

        assertNotEquals(straight, halfTurn)
        assertNotEquals(straight.hashCode(), halfTurn.hashCode())
        assertEquals(halfTurn, PageTransform(3, RectF(rect), rotation = PageRotation.ROTATION_180))
    }

    @Test
    fun `an unturned transform is unturned by default`() {
        assertEquals(PageRotation.ROTATION_0, PageTransform(0, RectF()).rotation)
    }
}
