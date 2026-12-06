package com.lanraragi.reader.widget

import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.view.View
import android.widget.ImageView
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A letterboxed cover gets round corners on the image, not on its empty slot. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ImageBoundsOutlineTest {

    private val context = ApplicationProvider.getApplicationContext<android.content.Context>()

    private fun outlineOf(view: ImageView): Outline {
        view.measure(
            View.MeasureSpec.makeMeasureSpec(200, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 200, 400)
        return Outline().also { ImageBoundsOutline(8f).getOutline(view, it) }
    }

    @Test
    fun aFitCenterImageIsRoundedWhereItIsDrawn() {
        val view = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(BitmapDrawable(context.resources, Bitmap.createBitmap(100, 100, Bitmap.Config.ARGB_8888)))
        }
        val outline = outlineOf(view)
        val rect = Rect()
        assertTrue(outline.getRect(rect))
        assertEquals(Rect(0, 100, 200, 300), rect)
        assertEquals(8f, outline.radius)
    }

    @Test
    fun withoutAnImageTheWholeSlotIsRounded() {
        val outline = outlineOf(ImageView(context))
        val rect = Rect()
        assertTrue(outline.getRect(rect))
        assertEquals(Rect(0, 0, 200, 400), rect)
    }
}
