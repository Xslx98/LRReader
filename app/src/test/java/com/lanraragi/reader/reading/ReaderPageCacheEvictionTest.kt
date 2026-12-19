package com.lanraragi.reader.reading

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.awaitUntil
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * [ReaderPageCache.cleanupOldCaches]: when the cached pages outgrow the
 * limit, whole archives go, the one opened longest ago first, and no more of
 * them than it takes.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class ReaderPageCacheEvictionTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        ReaderPageCache.clearCache()
    }

    @After
    fun tearDown() {
        ReaderPageCache.clearCache()
    }

    /** Opens [arcid]'s cache (stamping the access) and waits for the clock to move past the stamp. */
    private fun open(arcid: String): File {
        val dir = ReaderPageCache.ensureCacheDir(context, arcid)
        val stamped = System.currentTimeMillis()
        awaitUntil(message = "the clock did not advance") { System.currentTimeMillis() > stamped }
        return dir
    }

    private fun File.holding(bytes: Int) = apply { File(this, "0001.jpg").writeBytes(ByteArray(bytes)) }

    private fun cached(vararg arcids: String) = arcids.filter { ReaderPageCache.getCacheDir(context, it).exists() }

    @Test
    fun `over the limit the archive opened longest ago is evicted, and no more than needed`() {
        open("first").holding(1_000)
        open("second").holding(1_000)
        open("third").holding(1_000)
        // Reading the first one again makes the second the oldest.
        open("first")

        ReaderPageCache.cleanupOldCaches(context, maxTotalBytes = 2_000)

        assertEquals(listOf("first", "third"), cached("first", "second", "third"))
    }

    @Test
    fun `a directory with no access stamp goes before any stamped one`() {
        open("stamped").holding(1_000)
        ReaderPageCache.getCacheDir(context, "unstamped").apply { mkdirs() }.holding(1_000)

        ReaderPageCache.cleanupOldCaches(context, maxTotalBytes = 1_000)

        assertEquals(listOf("stamped"), cached("stamped", "unstamped"))
    }
}
