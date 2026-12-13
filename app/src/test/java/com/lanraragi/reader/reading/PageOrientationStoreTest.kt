package com.lanraragi.reader.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.GalleryProvider.Companion.ROTATION_UNSET
import com.lanraragi.reader.reading.PageOrientationStore.Orientation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * What the reader asked for single pages (a turn, "show whole") is kept per
 * profile and archive, survives a new store over the same file, and leaves
 * nothing behind once a page is back to its automatic state or its profile
 * is gone.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class PageOrientationStoreTest {

    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("page_orientation_test", Context.MODE_PRIVATE)
    private val store = PageOrientationStore(prefs)

    @Test
    fun `turns and whole pages survive a new store, per profile and per archive`() {
        store.put(1L, "arc", 6, 270, unsplit = false)
        store.put(1L, "arc", 34, 0, unsplit = true)
        store.put(1L, "arc", 40, ROTATION_UNSET, unsplit = true)
        store.put(2L, "arc", 6, 90, unsplit = false)

        val reopened = PageOrientationStore(prefs)
        assertEquals(
            mapOf(6 to Orientation(270, false), 34 to Orientation(0, true), 40 to Orientation(ROTATION_UNSET, true)),
            reopened.read(1L, "arc"),
        )
        assertEquals(mapOf(6 to Orientation(90, false)), reopened.read(2L, "arc"))
        assertTrue(reopened.read(1L, "other").isEmpty())
    }

    @Test
    fun `a turn back to upright is kept apart from no turn at all`() {
        store.put(1L, "arc", 3, 360, unsplit = false)
        assertEquals(mapOf(3 to Orientation(0, false)), store.read(1L, "arc"))
        store.put(1L, "arc", 3, -90, unsplit = false)
        assertEquals(mapOf(3 to Orientation(270, false)), store.read(1L, "arc"))
    }

    @Test
    fun `a page back to its automatic state is forgotten, and the archive with its last page`() {
        store.put(1L, "arc", 3, 90, unsplit = false)
        store.put(1L, "arc", 3, ROTATION_UNSET, unsplit = false)
        assertTrue(store.read(1L, "arc").isEmpty())
        assertTrue("no empty entry left", prefs.all.isEmpty())
    }

    @Test
    fun `a deleted profile leaves nothing, other profiles keep theirs`() {
        store.put(1L, "a", 0, 90, unsplit = false)
        store.put(1L, "b", 0, 90, unsplit = false)
        store.put(11L, "a", 0, 180, unsplit = false)

        store.removeProfile(1L)
        assertTrue(store.read(1L, "a").isEmpty())
        assertTrue(store.read(1L, "b").isEmpty())
        assertEquals("profile 11 is not profile 1's prefix", 1, store.read(11L, "a").size)
    }

    @Test
    fun `a value it cannot read loses only the bad tokens`() {
        assertEquals(
            mapOf(2 to Orientation(90, false), 5 to Orientation(ROTATION_UNSET, true)),
            PageOrientationStore.decode("2:r90,x:r90,3:r45,4:q,-1:r90,5:u,6:,7"),
        )
        assertEquals("1:r0u,2:u,10:r270", PageOrientationStore.encode(
            mapOf(10 to Orientation(270, false), 2 to Orientation(ROTATION_UNSET, true), 1 to Orientation(0, true)),
        ))
    }
}
