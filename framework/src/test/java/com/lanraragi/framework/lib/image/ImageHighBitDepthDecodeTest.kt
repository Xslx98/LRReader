package com.lanraragi.framework.lib.image

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.BitmapDrawable
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Neon audit 2026-12-10 P10: a 16-bit PNG (or 10-bit AVIF/HEIF) page decodes
 * to a config the native tile upload cannot read. The ARGB_8888 conversion
 * used to run on the GL render thread at the first tile upload, a frame
 * spike per page, and kept both bitmaps (8 + 4 bytes per pixel). A reader
 * page is now converted at decode, on the decoder thread.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageHighBitDepthDecodeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun setUp() {
        Image.screenWidth = 1080
        Image.screenHeight = 1920
    }

    @After
    fun forgetTheScreen() {
        Image.screenWidth = 0
        Image.screenHeight = 0
    }

    private fun sixteenBitPng(width: Int, height: Int): File {
        val file = tmp.newFile("f16_${width}x$height.png")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.RGBA_F16)
        try {
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    @Test
    fun `a reader page with a high-bit-depth source is ARGB_8888 once decoded`() {
        val file = sixteenBitPng(200, 300)
        // Precondition: the platform decoder really gives a non-8888 bitmap here.
        val plain = ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, _, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
        }
        assertNotEquals(Bitmap.Config.ARGB_8888, plain.config)
        plain.recycle()

        val image = FileInputStream(file).use { Image.decode(it, false) }
        assertNotNull(image)
        val bitmap = (image!!.getDrawable() as BitmapDrawable).bitmap
        assertEquals(Bitmap.Config.ARGB_8888, bitmap.config)
        assertEquals(200 * 300 * 4, image.byteCount)
        image.recycle()
    }
}
