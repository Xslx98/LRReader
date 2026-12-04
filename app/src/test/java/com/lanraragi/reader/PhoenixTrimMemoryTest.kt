package com.lanraragi.reader

import android.app.Application
import android.content.ComponentCallbacks2
import coil3.ImageLoader
import com.lanraragi.reader.module.IClientModule
import com.lanraragi.reader.module.IDataModule
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The :phoenix process returns from [LRReaderApplication.onCreate] before the
 * boot (STAB-10), so ServiceRegistry is never initialised there. When
 * PhoenixActivity hid after a restart (the app-language switch), the system
 * sent that process onTrimMemory(UI_HIDDEN), which cleared the registry's
 * caches and crashed the process.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PhoenixTrimMemoryTest {

    @Test
    fun `an application that never booted leaves the registry's caches alone`() {
        val cleared = mutableListOf<String>()
        val data = stubDataModule()
        ServiceRegistry.initializeForTest(
            coroutine = null,
            client = object : IClientModule {
                override val coverImageLoader: ImageLoader get() = throw UnsupportedOperationException()
                override fun clearMemoryCache() { cleared += "covers" }
                override fun clearCoverCaches() { cleared += "cover disk" }
            },
            data = object : IDataModule by data {
                override fun clearArchiveDetailCache() { cleared += "archive details" }
            },
        )

        LRReaderApplication().onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)

        assertEquals(emptyList<String>(), cleared)
    }
}
