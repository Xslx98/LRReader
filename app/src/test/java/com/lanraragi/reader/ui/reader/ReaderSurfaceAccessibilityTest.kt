package com.lanraragi.reader.ui.reader

import android.content.Context
import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.GalleryView
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The reader's GL page surface draws pages but exposes no nodes (audit
 * 2026-11-30 P1-13): TalkBack gets the page position as its description
 * and the page keys' and menu key's calls as actions.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ReaderSurfaceAccessibilityTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private var menuTaps = 0
    private val input = GalleryInputHandler(object : GalleryInputHandler.Callback {
        override fun onTapMenuArea() {
            menuTaps++
        }
    })
    private val surface = View(context)

    @After
    fun releaseTimer() {
        input.shutdown()
    }

    private fun actionLabels(): List<String> =
        AccessibilityNodeInfoCompat.wrap(surface.createAccessibilityNodeInfo())
            .actionList.mapNotNull { it.label?.toString() }

    @Test
    fun theSurfaceOffersPageTurnsAndTheMenu() {
        ReaderChromeController.bindSurfaceActions(surface, input)

        assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_YES, surface.importantForAccessibility)
        assertEquals(listOf("Next page", "Previous page", "Show or hide the menu"), actionLabels())
    }

    @Test
    fun theMenuActionIsTheMenuKeysCall() {
        ReaderChromeController.bindSurfaceActions(surface, input)
        val menu = AccessibilityNodeInfoCompat.wrap(surface.createAccessibilityNodeInfo())
            .actionList.single { it.label == "Show or hide the menu" }

        assertEquals(true, ViewCompat.performAccessibilityAction(surface, menu.id, null))
        assertEquals(1, menuTaps)
    }

    @Test
    fun theDescriptionFollowsTheSlidersPageLikeTheTopBar() {
        val slider = GallerySliderController()
        val topBar = mutableListOf<String>()
        ReaderChromeController.followPage(slider, surface) { index, last, size, _ -> topBar += "$index-$last/$size" }
        // Before the provider reports a size there is no page to name.
        assertNull(surface.contentDescription)

        slider.size = 20
        slider.currentIndex = 2
        assertEquals("Page 3 of 20", surface.contentDescription)
        slider.setShownPages(2, 3)
        assertEquals("Pages 3 to 4 of 20", surface.contentDescription)
        assertEquals(listOf("0-0/0", "0-0/20", "2-2/20", "2-3/20"), topBar.distinct())
    }

    @Test
    fun theDescriptionNamesTheHalfOfASplitPage() {
        val slider = GallerySliderController()
        val halves = mutableListOf<Int>()
        ReaderChromeController.followPage(slider, surface) { _, _, _, half -> halves += half }
        slider.size = 20
        slider.currentIndex = 2
        slider.setShownHalf(2, GalleryView.HALF_SECOND)
        assertEquals("Page 3, part 2 of 2, of 20", surface.contentDescription)
        assertEquals(GalleryView.HALF_SECOND, halves.last())
        slider.currentIndex = 3
        assertEquals("Page 4 of 20", surface.contentDescription)
    }

    @Test
    fun theDescriptionNeverNamesASplitPageWholeOnTheWayToItsHalf() {
        val slider = GallerySliderController()
        val descriptions = mutableListOf<CharSequence?>()
        ReaderChromeController.followPage(slider, surface) { _, _, _, _ -> }
        slider.size = 20
        slider.currentIndex = 6
        val follow = slider.onPageChanged
        slider.onPageChanged = { index, last, size, half ->
            follow?.invoke(index, last, size, half)
            descriptions += surface.contentDescription
        }
        // GalleryView's order for a new split page: the half, then the index.
        slider.setShownHalf(7, GalleryView.HALF_FIRST)
        slider.currentIndex = 7
        assertEquals(listOf<CharSequence?>("Page 8, part 1 of 2, of 20"), descriptions.distinct())
    }
}
