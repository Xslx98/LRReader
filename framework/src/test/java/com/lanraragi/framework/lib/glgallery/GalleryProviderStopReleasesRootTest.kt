package com.lanraragi.framework.lib.glgallery

import com.lanraragi.framework.lib.glview.image.ImageWrapper
import com.lanraragi.framework.lib.glview.view.GLRoot
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

/**
 * Neon audit 2026-12-10 A2: an app-scoped job (the reading-progress sync)
 * may keep a stopped provider alive for a while. The provider must not keep
 * the GLRoot, which is the reader's GLRootView and so the whole destroyed
 * Activity, nor post work to it after stop().
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class GalleryProviderStopReleasesRootTest {

    private class TestProvider : GalleryProvider(cacheMaxBytes = 1024) {
        override fun size(): Int = 3
        override fun onRequest(index: Int) = Unit
        override fun onForceRequest(index: Int) = Unit
        override fun onCancelRequest(index: Int) = Unit
        override fun getError(): String? = null
    }

    private class QuietListener : GalleryProvider.Listener {
        override fun onDataChanged() = Unit
        override fun onPageWait(index: Int) = Unit
        override fun onPagePercent(index: Int, percent: Float) = Unit
        override fun onPageSucceed(index: Int, image: ImageWrapper) = Unit
        override fun onPageFailed(index: Int, error: String?) = Unit
        override fun onDataChanged(index: Int) = Unit
    }

    @Test
    fun `after stop nothing is posted to the reader's GLRoot`() {
        var posted = 0
        val root = Proxy.newProxyInstance(GLRoot::class.java.classLoader, arrayOf(GLRoot::class.java)) { _, method, _ ->
            if (method.name == "addOnGLIdleListener") posted++
            null
        } as GLRoot
        val provider = TestProvider()
        provider.setGLRoot(root)
        provider.setListener(QuietListener())
        provider.start()
        provider.notifyDataChanged()
        assertEquals(1, posted)

        provider.stop()
        provider.notifyDataChanged()
        provider.notifyPageWait(1)

        assertEquals(1, posted)
    }
}
