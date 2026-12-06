package com.lanraragi.reader.widget

import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView.ScaleType
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.R
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The gallery cover boxes (owner ruling 2026-12-06): every cover fills its
 * box, a landscape one included (it used to sit between letterbox bands), the
 * 48dp failure icon is shown whole, and the list card's cover sits inset with
 * a corner parallel to the card's. 160 dpi, so 1dp = 1px.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = android.app.Application::class)
class GalleryCoverBoxTest {

    private val ctx = ContextThemeWrapper(ApplicationProvider.getApplicationContext(), R.style.AppTheme)

    private fun sized(w: Int, h: Int): Drawable = object : ColorDrawable(0) {
        override fun getIntrinsicWidth() = w
        override fun getIntrinsicHeight() = h
    }

    private fun assertCoverRule(box: LoadImageViewNew) {
        for ((w, h) in listOf(1600 to 900, 1000 to 1000, 800 to 1200, 100 to 1000)) {
            box.onPreSetImageDrawable(sized(w, h), true)
            assertEquals("cover ${w}x$h", ScaleType.CENTER_CROP, box.scaleType)
        }
        box.onPreSetImageDrawable(sized(48, 48), false)
        assertEquals("failure icon", ScaleType.CENTER_INSIDE, box.scaleType)
        box.onPreSetImageDrawable(sized(1600, 900), true)
        assertEquals("a recycled box after a failure", ScaleType.CENTER_CROP, box.scaleType)
    }

    @Test
    fun `list cover box crops every cover and shows the failure icon whole`() {
        assertCoverRule(FixedThumbNew(ctx))
    }

    @Test
    fun `grid cover box crops every cover and shows the failure icon whole`() {
        assertCoverRule(TileThumbNew(ctx))
    }

    @Test
    fun `list card cover is a 2-3 box inset 4dp with an 8dp corner`() {
        val parent = FrameLayout(ctx)
        val card = LayoutInflater.from(ctx).inflate(R.layout.item_gallery_list_new, parent, false)
        parent.addView(card)
        parent.measure(
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        parent.layout(0, 0, 400, parent.measuredHeight)

        val cover = card.findViewById<FixedThumbNew>(R.id.thumb_new)
        assertEquals(64, cover.width)
        assertEquals(96, cover.height)
        val coverParent = cover.parent as ViewGroup
        assertEquals(4, cover.left - coverParent.paddingLeft)
        assertEquals(4, cover.top - coverParent.paddingTop)
        val corner = cover.shapeAppearanceModel.topLeftCornerSize.getCornerSize(android.graphics.RectF(0f, 0f, 64f, 96f))
        assertEquals(8f, corner, 0f)
        // A one-line title: the card is the cover plus its insets, no dead space.
        assertEquals(104, card.height)
    }
}
