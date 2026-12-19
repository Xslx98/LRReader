package com.lanraragi.framework.lib.image

import android.graphics.Bitmap
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * A reader decode keeps the page's size in its file ([Image.sourceWidth]),
 * whatever it was sampled to, and asks the sideways predicate with that size
 * at the header: a page shown turned and split is sampled for its turned
 * halves ([Image.readerRotated]).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ImageSidewaysDecodeTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Before
    fun setUp() {
        // A small screen so a small file shows the sampling: 108 x 240.
        Image.screenWidth = 108
        Image.screenHeight = 240
    }

    @After
    fun tearDown() {
        Image.screenWidth = 0
        Image.screenHeight = 0
        Image.splitWideSource = { false }
    }

    /** A 300 x 420 page: a 420 x 300 spread stored sideways. */
    private fun sidewaysPng(): File = png(300, 420)

    private fun png(width: Int, height: Int): File {
        val file = tmp.newFile("page-${width}x$height.png")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            FileOutputStream(file).use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        } finally {
            bitmap.recycle()
        }
        return file
    }

    @Test
    fun `the source size is the file's, not the sampled bitmap's`() {
        val image = FileInputStream(sidewaysPng()).use { Image.decode(it, false) }
        assertNotNull(image)
        // FIT on 108 x 240: sample 2 (150 x 210 decoded).
        assertEquals(150, image!!.width)
        assertEquals(300, image.sourceWidth)
        assertEquals(420, image.sourceHeight)
        assertFalse(image.readerRotated)
        image.recycle()
    }

    @Test
    fun `a page the predicate calls sideways is sampled for its turned halves while split is on`() {
        Image.splitWideSource = { true }
        val asked = mutableListOf<Pair<Int, Int>>()
        val image = FileInputStream(sidewaysPng()).use { stream ->
            Image.decode(stream, false) { w, h ->
                asked += w to h
                true
            }
        }
        assertNotNull(image)
        assertEquals(listOf(300 to 420), asked)
        assertTrue(image!!.readerRotated)
        // Turned 420 x 300, each half 210 x 300: sample 1 keeps a half at its 1x fit.
        assertEquals(300, image.width)
        image.recycle()
    }

    @Test
    fun `without split the predicate is not acted on`() {
        val image = FileInputStream(sidewaysPng()).use { Image.decode(it, false) { _, _ -> true } }
        assertNotNull(image)
        assertFalse(image!!.readerRotated)
        assertEquals(150, image.width)
        image.recycle()
    }

    @Test
    fun `a page not wide enough once turned is never sampled turned`() {
        Image.splitWideSource = { true }
        // 300 x 330 turned is 330 x 300 (1.1): it would not split, so the
        // predicate is not asked and the page is not marked turned.
        var asked = false
        val image = FileInputStream(png(300, 330)).use { stream ->
            Image.decode(stream, false) { _, _ ->
                asked = true
                true
            }
        }
        assertNotNull(image)
        assertFalse(asked)
        assertFalse(image!!.readerRotated)
        image.recycle()
    }
}
