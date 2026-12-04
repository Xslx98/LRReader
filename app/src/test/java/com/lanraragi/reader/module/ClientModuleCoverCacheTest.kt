package com.lanraragi.reader.module

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.stubNetworkModule
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/** [ClientModule.clearCoverCaches]: a profile delete empties the cover disk cache (audit C22). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ClientModuleCoverCacheTest {

    private lateinit var ctx: Context
    private lateinit var coverDir: File

    @Before
    fun setUp() {
        ctx = ApplicationProvider.getApplicationContext()
        coverDir = File(ctx.cacheDir, "cover")
        coverDir.deleteRecursively()
        // ClientModule registers its caches with the registry; start and end clean.
        ServiceRegistry.initializeForTest(coroutine = null)
    }

    @After
    fun tearDown() {
        ServiceRegistry.initializeForTest(coroutine = null)
        coverDir.deleteRecursively()
    }

    @Test
    fun `a loader never built in this process still empties the covers an earlier process cached`() {
        coverDir.mkdirs()
        File(coverDir, "journal").writeText("libcore.io.DiskLruCache")
        File(coverDir, "0123abcd.1").writeBytes(ByteArray(64))

        ClientModule(ctx, stubNetworkModule()).clearCoverCaches()

        assertTrue(coverDir.isDirectory)
        assertEquals(emptyList<String>(), coverDir.list()!!.toList())
    }

    @Test
    fun `a built loader drops its cached covers`() {
        val module = ClientModule(ctx, stubNetworkModule())
        val disk = module.coverImageLoader.diskCache!!
        val editor = disk.openEditor("https://gone.example/api/archives/a/thumbnail")!!
        disk.fileSystem.write(editor.data) { writeUtf8("cover") }
        editor.commit()
        disk.openSnapshot("https://gone.example/api/archives/a/thumbnail")!!.close()

        module.clearCoverCaches()

        assertNull(disk.openSnapshot("https://gone.example/api/archives/a/thumbnail"))
    }
}
