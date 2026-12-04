package com.lanraragi.reader.reading

import android.content.Context
import android.content.ContextWrapper
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * `Context.getCacheDir()` reads the disk on every call; the reader's start()
 * asks for a page-cache path on the main thread, so the root is resolved once.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class ReaderPageCacheRootTest {

    /** An application context of its own that counts cache-dir lookups. */
    private class CountingApp(base: Context) : ContextWrapper(base) {
        var cacheDirCalls = 0
        override fun getApplicationContext(): Context = this
        override fun getCacheDir(): File {
            cacheDirCalls++
            return super.getCacheDir()
        }
    }

    private fun countingApp() = CountingApp(ApplicationProvider.getApplicationContext())

    @Test
    fun a_primed_root_never_asks_the_context_again() {
        val app = countingApp()
        ReaderPageCache.primeCacheRoot(app)
        assertEquals(1, app.cacheDirCalls)

        ReaderPageCache.getCacheDir(app, "abc")
        ReaderPageCache.getCacheFile(app, "abc", 3)
        assertEquals(1, app.cacheDirCalls)
    }

    @Test
    fun paths_are_unchanged() {
        val app = countingApp()
        val expected = File(app.baseContext.cacheDir, "lrr_pages/abc")
        assertEquals(expected, ReaderPageCache.getCacheDir(app, "abc"))
        assertEquals(File(expected, "page_3"), ReaderPageCache.getCacheFile(app, "abc", 3))
        val hostile = "../../shared_prefs/x"
        assertEquals(
            File(app.baseContext.cacheDir, "lrr_pages/${ReaderPageCache.cacheDirName(hostile)}"),
            ReaderPageCache.getCacheDir(app, hostile),
        )
    }

    @Test
    fun another_application_context_resolves_its_own_root() {
        val first = countingApp()
        ReaderPageCache.primeCacheRoot(first)
        val second = countingApp()
        ReaderPageCache.getCacheDir(second, "abc")
        assertEquals(1, second.cacheDirCalls)
    }
}
