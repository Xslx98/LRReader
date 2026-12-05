package com.lanraragi.reader.module

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.reading.ReadingDownloadHooks
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Wiring the production [DataModule] must keep, whatever the test doubles do. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class DataModuleWiringTest {

    @Test
    fun `downloads reach the real reader, not a test no-op`() {
        val hooks = DataModule(ApplicationProvider.getApplicationContext()).downloadReadingHooks
        assertTrue(hooks.javaClass.name, hooks is ReadingDownloadHooks)
    }
}
