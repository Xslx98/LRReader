package com.lanraragi.reader.reading

import android.graphics.Bitmap
import com.lanraragi.framework.lib.image.Image
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Audit C18: the detail preload dies with its screen and is never decoded twice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class ReaderPageCacheWarmOwnershipTest {

    private val arcid = "a".repeat(40)

    @After
    fun tearDown() {
        // Drain the slot so the next test starts empty.
        runBlocking { ReaderPageCache.consumeDecodedPage(arcid, 3)?.recycle() }
    }

    @Test
    fun cancelling_the_owner_cancels_the_app_scope_warm() = runBlocking {
        val warm = CoroutineScope(Dispatchers.Default + Job()).launch { awaitCancellation() }
        val started = CompletableDeferred<Unit>()
        val owner = launch(Dispatchers.Default) {
            started.complete(Unit)
            ReaderPageCache.joinOwned(warm)
        }
        started.await()
        withTimeout(5_000) { owner.cancelAndJoin() }
        withTimeout(5_000) { warm.join() }
        assertTrue(warm.isCancelled)
    }

    @Test
    fun warm_slot_is_reported_only_for_its_archive_and_page() {
        val image = Image.create(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))!!
        ReaderPageCache.storeDecodedSlotForTest(arcid, 3, image)

        assertTrue(ReaderPageCache.hasWarmSlot(arcid, 3))
        assertFalse(ReaderPageCache.hasWarmSlot(arcid, 4))
        assertFalse(ReaderPageCache.hasWarmSlot("b".repeat(40), 3))
        assertFalse("a check must not consume or recycle the slot", image.isRecycled)
    }

    private fun bitmap() = Image.create(Bitmap.createBitmap(4, 4, Bitmap.Config.ARGB_8888))!!

    @Test
    fun foreignOwnerReorderedPagesAndOtherMountCannotStealTheOnlySlot() = runBlocking {
        val paths = arrayOf("p1", "p2", "p3", "p4")
        val source = WarmSource.remote(3, "https://a/one/", paths)
        val page = bitmap()
        ReaderPageCache.storeDecodedSlotForTest(arcid, 3, page, source)
        for (other in listOf(
            WarmSource.remote(4, "https://a/one/", paths),
            WarmSource.remote(3, "https://a/two/", paths),
            WarmSource.remote(3, "https://a/one", paths.reversedArray()),
        )) {
            assertTrue(ReaderPageCache.consumeDecodedPage(arcid, 3, source = other) == null)
            assertFalse(page.isRecycled)
        }
        val match = WarmSource.remote(3, "https://a/one", paths.copyOf())
        assertTrue(page === ReaderPageCache.consumeDecodedPage(arcid, 3, source = match))
        page.recycle()
    }

    @Test
    fun finalClaimDiscardsIncompatibleSamplingWithoutPublishingIt() = runBlocking {
        val page = bitmap()
        val source = WarmSource.remote(3, "https://a", arrayOf("p"))
        val split = com.lanraragi.framework.lib.image.ReaderSampling(com.lanraragi.framework.lib.image.PageFit.FIT_WIDTH, !page.readerSplitWide)
        ReaderPageCache.storeDecodedSlotForTest(arcid, 3, page, source)
        assertTrue(ReaderPageCache.consumeDecodedPage(arcid, 3, sampling = split, source = source) == null)
        assertTrue(page.isRecycled)
    }

    @Test
    fun unknownOrUnrelatedJobNeverConsumesProviderWaitBudget() = runBlocking {
        val source = WarmSource.remote(3, "https://a", arrayOf("p"))
        val page = bitmap()
        val sample = com.lanraragi.framework.lib.image.ReaderSampling(com.lanraragi.framework.lib.image.PageFit.FIT_WIDTH, page.readerSplitWide)
        page.recycle()
        val warm = Job()
        try {
            ReaderPageCache.registerActiveWarmupForTest(arcid, warm)
            withTimeout(500) { ReaderPageCache.consumeDecodedPage(arcid, 3, 5000, sample, source) }
            ReaderPageCache.registerActiveWarmupForTest(arcid, warm, WarmTarget(source, 2, sample))
            withTimeout(500) { ReaderPageCache.consumeDecodedPage(arcid, 3, 5000, sample, source) }
            assertTrue(warm.isActive)
        } finally {
            warm.cancel()
        }
    }

    @Test
    fun unrelatedWarmJobDoesNotHideACompatibleTarget() = runBlocking {
        val home = WarmSource.remote(1, "https://home", arrayOf("p"))
        val other = WarmSource.remote(2, "https://work", arrayOf("p"))
        val mode = com.lanraragi.framework.lib.image.ReaderSampling(com.lanraragi.framework.lib.image.PageFit.FIT_WIDTH, false)
        val warm = Job()
        val foreign = Job()
        try {
            ReaderPageCache.registerActiveWarmupForTest(arcid, warm, WarmTarget(home, 3, mode))
            ReaderPageCache.registerActiveWarmupForTest(arcid, foreign, WarmTarget(other, 3, mode))
            val request = launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                ReaderPageCache.consumeDecodedPage(arcid, 3, 5000, mode, home)
            }
            assertTrue(request.isActive)
            warm.complete()
            withTimeout(500) { request.join() }
            assertTrue(foreign.isActive)
        } finally {
            warm.cancel()
            foreign.cancel()
        }
    }
}
