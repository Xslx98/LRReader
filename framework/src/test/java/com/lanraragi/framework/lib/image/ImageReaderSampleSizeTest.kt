package com.lanraragi.framework.lib.image

import com.lanraragi.framework.lib.glgallery.GalleryView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Reader page sampling by scale mode (owner decision 2026-10-06, audits R1 /
 * PERF-02): [Image.readerSampleSize] keeps the decoded page at or above what
 * the mode shows at 1x zoom, in both screen orientations, and no larger.
 * A tall strip in FIT counts at its width fit (owner decision 2026-12-02).
 */
class ImageReaderSampleSizeTest {

    private val w = 1080
    private val h = 2400

    @Test
    fun `fit samples by the larger ratio (scan on a phone)`() {
        // Decoded 1400x2000: portrait fit shows 1080x1543, landscape 756x1080.
        // The old min-ratio rule kept 2800x4000 (44.8 MB instead of 11.2 MB).
        assertEquals(2, Image.readerSampleSize(2800, 4000, w, h, PageFit.FIT))
    }

    @Test
    fun `fit sample does not depend on the current orientation`() {
        assertEquals(
            Image.readerSampleSize(2800, 4000, w, h, PageFit.FIT),
            Image.readerSampleSize(2800, 4000, h, w, PageFit.FIT)
        )
        assertEquals(
            Image.readerSampleSize(14400, 3200, w, h, PageFit.FIT),
            Image.readerSampleSize(14400, 3200, h, w, PageFit.FIT)
        )
    }

    @Test
    fun `wide page in fit is bounded by the landscape fit`() {
        // 14400x3200 decoded at sample 1 was 184 MB. Sample 6 -> 2400x533:
        // full width when the phone is turned to landscape, about 5 MB.
        val sample = Image.readerSampleSize(14400, 3200, w, h, PageFit.FIT)
        assertEquals(6, sample)
        assertTrue(14400 / sample >= h)
    }

    @Test
    fun `tall strip in fit width keeps full width`() {
        // 1000x30000 webtoon strip: narrower than the screen, so never sampled.
        assertEquals(1, Image.readerSampleSize(1000, 30000, w, h, PageFit.FIT_WIDTH))
        assertEquals(1, Image.readerSampleSize(1440, 60000, w, h, PageFit.FIT_WIDTH))
    }

    @Test
    fun `tall strip in fit keeps full width`() {
        // 900x9456 strip: the height-bound sample was 3 (300 px wide, blurry once
        // zoomed to the screen width); FIT now samples it as FIT_WIDTH does.
        assertEquals(1, Image.readerSampleSize(900, 9456, w, h, PageFit.FIT))
        assertEquals(1, Image.readerSampleSize(1000, 30000, w, h, PageFit.FIT))
        assertEquals(1, Image.readerSampleSize(3000, 30000, w, h, PageFit.FIT))
        assertEquals(2, Image.readerSampleSize(4800, 60000, w, h, PageFit.FIT))
    }

    @Test
    fun `a strip is twice the screen aspect ratio in either orientation`() {
        // The phone is 2400 / 1080 = 2.22 tall, so a strip is >= 4.44 tall.
        // 4000x17000 (4.25) keeps the fit sample; 4000x18000 (4.5) keeps 4000 / 2400.
        assertEquals(7, Image.readerSampleSize(4000, 17000, w, h, PageFit.FIT))
        assertEquals(1, Image.readerSampleSize(4000, 18000, w, h, PageFit.FIT))
        assertEquals(
            Image.readerSampleSize(4000, 18000, w, h, PageFit.FIT),
            Image.readerSampleSize(4000, 18000, h, w, PageFit.FIT)
        )
        // Exactly at the bound (2400 * 2 / 1080 = 4.444): 4000x17777 stays a page,
        // 4000x17778 is a strip.
        assertEquals(7, Image.readerSampleSize(4000, 17777, w, h, PageFit.FIT))
        assertEquals(1, Image.readerSampleSize(4000, 17778, w, h, PageFit.FIT))
        assertEquals(1, Image.readerSampleSize(4000, 17778, h, w, PageFit.FIT))
    }

    @Test
    fun `fit width samples by the width against the longer screen side`() {
        // 2160x3000: landscape fit width shows 2400 px wide, so it stays full.
        assertEquals(1, Image.readerSampleSize(2160, 3000, w, h, PageFit.FIT_WIDTH))
        // 4800x6000 -> 2400 px wide, enough for either orientation.
        assertEquals(2, Image.readerSampleSize(4800, 6000, w, h, PageFit.FIT_WIDTH))
        assertEquals(6, Image.readerSampleSize(14400, 3200, w, h, PageFit.FIT_WIDTH))
    }

    @Test
    fun `fit height samples by the height against the longer screen side`() {
        assertEquals(1, Image.readerSampleSize(2160, 3000, w, h, PageFit.FIT_HEIGHT))
        assertEquals(4, Image.readerSampleSize(4000, 10000, w, h, PageFit.FIT_HEIGHT))
        // A tall strip in fit height is shown 2400 px tall: heavily sampled.
        assertEquals(12, Image.readerSampleSize(1000, 30000, w, h, PageFit.FIT_HEIGHT))
    }

    @Test
    fun `origin keeps the old both-sides-above-the-screen rule`() {
        assertEquals(2, Image.readerSampleSize(5000, 6000, w, h, PageFit.ORIGIN))
        assertEquals(1, Image.readerSampleSize(14400, 3200, w, h, PageFit.ORIGIN))
        assertEquals(1, Image.readerSampleSize(2800, 4000, w, h, PageFit.ORIGIN))
    }

    @Test
    fun `no screen size disables sampling`() {
        for (fit in PageFit.entries) {
            assertEquals(1, Image.readerSampleSize(14400, 32000, 0, 0, fit))
        }
    }

    /**
     * Property over a grid of page sizes: the sample never shrinks a page below
     * its 1x display size in either orientation, and one more step would.
     */
    @Test
    fun `sample is the largest that keeps the 1x size in both orientations`() {
        val sizes = intArrayOf(300, 700, 1000, 1080, 1500, 2160, 2400, 2800, 4000, 5000, 9000, 14400, 30000)
        for (fit in listOf(PageFit.FIT, PageFit.FIT_WIDTH, PageFit.FIT_HEIGHT)) {
            for (sw in sizes) {
                for (sh in sizes) {
                    val sample = Image.readerSampleSize(sw, sh, w, h, fit)
                    val needed = listOf(w to h, h to w).maxOf { (vw, vh) -> displayScale(fit, sw, sh, vw, vh) }
                    // decoded side = source / sample must be >= source * displayScale
                    assertTrue("$fit ${sw}x$sh sample $sample", sample == 1 || sample * needed <= 1.0)
                    assertTrue("$fit ${sw}x$sh sample $sample not maximal", (sample + 1) * needed > 1.0)
                }
            }
        }
    }

    private fun displayScale(fit: PageFit, sw: Int, sh: Int, vw: Int, vh: Int): Double = when (fit) {
        // A strip (at least twice the screen's portrait aspect, w x h being the
        // portrait screen; Image.TALL_STRIP_ASPECT_FACTOR) is shown at its width
        // fit, as the reader zooms it there.
        PageFit.FIT -> if (sh.toLong() * w >= 2L * h * sw) {
            vw.toDouble() / sw
        } else {
            minOf(vw.toDouble() / sw, vh.toDouble() / sh)
        }
        PageFit.FIT_WIDTH -> vw.toDouble() / sw
        PageFit.FIT_HEIGHT -> vh.toDouble() / sh
        PageFit.ORIGIN -> 1.0
    }

    @Test
    fun `reading direction and scale mode map to the effective fit`() {
        val pager = GalleryView.LAYOUT_RIGHT_TO_LEFT
        assertEquals(PageFit.FIT, PageFit.of(pager, GalleryView.SCALE_FIT))
        assertEquals(PageFit.FIT_WIDTH, PageFit.of(GalleryView.LAYOUT_LEFT_TO_RIGHT, GalleryView.SCALE_FIT_WIDTH))
        assertEquals(PageFit.FIT_HEIGHT, PageFit.of(pager, GalleryView.SCALE_FIT_HEIGHT))
        assertEquals(PageFit.ORIGIN, PageFit.of(pager, GalleryView.SCALE_ORIGIN))
        assertEquals(PageFit.ORIGIN, PageFit.of(pager, GalleryView.SCALE_FIXED))
        // The top-to-bottom layout always shows pages at the view width.
        for (scale in intArrayOf(
            GalleryView.SCALE_FIT, GalleryView.SCALE_FIT_HEIGHT, GalleryView.SCALE_ORIGIN, GalleryView.SCALE_FIXED
        )) {
            assertEquals(PageFit.FIT_WIDTH, PageFit.of(GalleryView.LAYOUT_TOP_TO_BOTTOM, scale))
        }
    }

    @Test
    fun `split wide page keeps each half at its portrait fit`() {
        // 4199x3000 two-page scan: the whole-page rule gives 2 (half 1049 px on
        // a 1080 px screen); split keeps the half at 1x.
        assertEquals(2, Image.readerSampleSize(4199, 3000, w, h, PageFit.FIT))
        assertEquals(1, Image.readerSampleSize(4199, 3000, w, h, PageFit.FIT, splitWide = true))
        // 6480x4500: 4 whole (half 810 px), 3 split (half 1080 px).
        assertEquals(4, Image.readerSampleSize(6480, 4500, w, h, PageFit.FIT))
        assertEquals(3, Image.readerSampleSize(6480, 4500, w, h, PageFit.FIT, splitWide = true))
    }

    @Test
    fun `split sample never leaves a half below its 1x fit, in either orientation`() {
        for ((sw, sh) in listOf(4199 to 3000, 6480 to 4500, 5200 to 3500, 2800 to 2000, 9000 to 6000)) {
            for (screen in listOf(1080 to 2400, 1440 to 3200, 2400 to 1080)) {
                val shortSide = minOf(screen.first, screen.second)
                val longSide = maxOf(screen.first, screen.second)
                for (fit in listOf(PageFit.FIT, PageFit.FIT_WIDTH)) {
                    val sample = Image.readerSampleSize(sw, sh, screen.first, screen.second, fit, splitWide = true)
                    val halfW = sw / sample / 2.0
                    val halfH = sh / sample.toDouble()
                    val shown = if (fit == PageFit.FIT_WIDTH) {
                        shortSide / halfW
                    } else {
                        minOf(shortSide / halfW, longSide / halfH)
                    }
                    // Sample 1 is every pixel: a source smaller than the screen can't do better.
                    assertTrue(
                        "$sw x $sh on $screen $fit: half drawn at ${shown}x, sample $sample",
                        sample == 1 || shown <= 1.0 + 1e-9
                    )
                }
            }
        }
    }

    @Test
    fun `split changes nothing for pages that are not wide or modes that keep pixels`() {
        // Portrait page, square art (1.1) and the threshold itself stay whole.
        assertEquals(
            Image.readerSampleSize(2800, 4000, w, h, PageFit.FIT),
            Image.readerSampleSize(2800, 4000, w, h, PageFit.FIT, splitWide = true)
        )
        assertEquals(
            Image.readerSampleSize(4400, 4000, w, h, PageFit.FIT),
            Image.readerSampleSize(4400, 4000, w, h, PageFit.FIT, splitWide = true)
        )
        assertEquals(
            Image.readerSampleSize(4600, 4000, w, h, PageFit.FIT),
            Image.readerSampleSize(4600, 4000, w, h, PageFit.FIT, splitWide = true)
        )
        for (fit in listOf(PageFit.FIT_HEIGHT, PageFit.ORIGIN)) {
            assertEquals(
                Image.readerSampleSize(6480, 4500, w, h, fit),
                Image.readerSampleSize(6480, 4500, w, h, fit, splitWide = true)
            )
        }
    }

    @Test
    fun `a sideways spread keeps each half of the turned page at its portrait fit`() {
        // 3000x4199 (a 4199x3000 spread stored sideways): 2 as a portrait page
        // (the turned half would reach 1049 px on a 1080 px screen), 1 turned.
        assertEquals(2, Image.readerSampleSize(3000, 4199, w, h, PageFit.FIT, splitWide = true))
        assertEquals(1, Image.readerSampleSize(3000, 4199, w, h, PageFit.FIT, splitWide = true, rotated = true))
        // 4500x6480: 4 as a portrait page, 3 turned (half 1080 px).
        assertEquals(3, Image.readerSampleSize(4500, 6480, w, h, PageFit.FIT, splitWide = true, rotated = true))
    }

    @Test
    fun `a sideways spread keeps its unturned 1x fit too (landscape shows it as stored)`() {
        // 4200x6000 in fit width: the turned halves alone would allow 2, but
        // shown unturned in landscape the page needs its 2400 px width.
        assertEquals(1, Image.readerSampleSize(4200, 6000, w, h, PageFit.FIT_WIDTH, splitWide = true, rotated = true))
        val pages = listOf(3000 to 4199, 4500 to 6480, 4200 to 6000, 2000 to 2800, 6000 to 9000)
        for ((screenW, screenH) in listOf(w to h, 1440 to 3200)) {
            for ((sw, sh) in pages) {
                for (fit in PageFit.entries) {
                    val label = "$sw x $sh $fit on $screenW x $screenH"
                    val turned = Image.readerSampleSize(sw, sh, screenW, screenH, fit, splitWide = true, rotated = true)
                    // Never coarser than the page shown as stored (landscape) ...
                    assertTrue(label, turned <= Image.readerSampleSize(sw, sh, screenW, screenH, fit))
                    // ... nor than the turned page split in portrait.
                    assertTrue(
                        label,
                        turned <= Image.readerSampleSize(sh, sw, screenW, screenH, fit, splitWide = true)
                    )
                }
            }
        }
        // 1440x3200 FIT: a turned half of 3000x4199 needs 1440 px of its 2100.
        assertEquals(1, Image.readerSampleSize(3000, 4199, 1440, 3200, PageFit.FIT, splitWide = true, rotated = true))
    }

    @Test
    fun `turning applies only to split sideways pages`() {
        // Without split, or when the turned page would not be wide, nothing changes.
        assertEquals(
            Image.readerSampleSize(3000, 4199, w, h, PageFit.FIT),
            Image.readerSampleSize(3000, 4199, w, h, PageFit.FIT, rotated = true)
        )
        assertEquals(
            Image.readerSampleSize(4000, 4400, w, h, PageFit.FIT, splitWide = true),
            Image.readerSampleSize(4000, 4400, w, h, PageFit.FIT, splitWide = true, rotated = true)
        )
    }

    @Test
    fun `split wide is strictly above the threshold`() {
        assertTrue(Image.isSplitWide(4199, 3000))
        assertFalse(Image.isSplitWide(4600, 4000))
        assertFalse(Image.isSplitWide(3000, 4199))
        assertFalse(Image.isSplitWide(0, 0))
    }
}
