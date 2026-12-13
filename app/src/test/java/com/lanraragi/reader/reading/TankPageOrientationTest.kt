package com.lanraragi.reader.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.framework.lib.glgallery.GalleryProvider.Companion.ROTATION_UNSET
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.reading.PageOrientationStore.Orientation
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * A tank keeps the reader's page turns with each member archive
 * (plan-straighten-sideways-spreads-2026-12 §8): a member's pages come back
 * at their places in the tank, and a page turned in the tank is stored as the
 * member's own page, so the archive read alone shows it the same.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class TankPageOrientationTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val store = PageOrientationStore.of(ctx)
    private lateinit var provider: TankGalleryProvider

    @Before
    fun setUp() {
        ServiceRegistry.initializeForTest(CoroutineModule())
        val seed = TankSessionSeed(
            "TANK_1", "Saga", PROFILE,
            listOf(TankMemberSeed("m1", "One", 3), TankMemberSeed("m2", "Two", 4)),
        )
        provider = TankGalleryProvider(ctx, seed)
    }

    @After
    fun tearDown() {
        provider.stop()
        store.removeProfile(PROFILE)
    }

    @Test
    fun `a member's pages come back at their places in the tank`() {
        store.put(PROFILE, "m2", 1, 90, unsplit = false)
        store.put(PROFILE, "m1", 0, ROTATION_UNSET, unsplit = true)

        provider.start()

        assertEquals("m2 page 1 is tank page 4", 90, provider.pageRotation(4))
        assertTrue(provider.isUnsplitPage(0))
        assertEquals(0, provider.pageRotation(1))
        assertFalse(provider.isUnsplitPage(4))
    }

    @Test
    fun `a page turned in the tank is stored as its member's page`() {
        provider.start()

        provider.rotatePage(3, 90)
        provider.togglePageSplit(1)

        // At once: a restore right after (a remap) must already read it.
        assertEquals(mapOf(0 to Orientation(90, false)), store.read(PROFILE, "m2"))
        assertEquals(mapOf(1 to Orientation(ROTATION_UNSET, true)), store.read(PROFILE, "m1"))
    }

    private companion object {
        const val PROFILE = 4L
    }
}
