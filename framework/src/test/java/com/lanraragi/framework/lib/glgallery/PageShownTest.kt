package com.lanraragi.framework.lib.glgallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** [PageShown.of]: the vertical part of a page's image inside the view. */
class PageShownTest {

    @Test
    fun aLongPageScrolledIntoTheMiddle_showsThatSlice() {
        // 1000 wide, 10000 tall, scrolled 4000 down, in a 2000-tall view.
        val shown = PageShown.of(imageTop = -4000f, imageBottom = 6000f, imageWidth = 1000f, viewHeight = 2000)!!

        assertEquals(0.4f, shown.top, 1e-6f)
        assertEquals(0.6f, shown.bottom, 1e-6f)
        assertEquals(10f, shown.aspect, 1e-6f)
        assertFalse(shown.isWhole)
    }

    @Test
    fun aPageInsideTheView_isWhole() {
        val shown = PageShown.of(imageTop = 300f, imageBottom = 1800f, imageWidth = 1000f, viewHeight = 2000)!!

        assertEquals(0f, shown.top, 0f)
        assertEquals(1f, shown.bottom, 0f)
        assertTrue(shown.isWhole)
    }

    @Test
    fun aPageOffScreenOrEmpty_hasNoSpan() {
        assertNull(PageShown.of(imageTop = 2100f, imageBottom = 3000f, imageWidth = 1000f, viewHeight = 2000))
        assertNull(PageShown.of(imageTop = 0f, imageBottom = 0f, imageWidth = 1000f, viewHeight = 2000))
    }
}
