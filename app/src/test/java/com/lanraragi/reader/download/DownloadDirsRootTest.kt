package com.lanraragi.reader.download

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.Settings
import com.lanraragi.reader.settings.DownloadSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Where a download's files are looked for ([DownloadDirs.resolveRootDir],
 * audit 2026-12-18 L-G9): under the root the row was stored with, so a later
 * change of the download location does not orphan it, and under the current
 * location when the row has no usable root.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class DownloadDirsRootTest {

    @get:Rule
    val appState = AppStateResetRule()

    @get:Rule
    val tmp = TemporaryFolder()

    private lateinit var current: File

    @Before
    fun setUp() {
        Settings.initialize(ApplicationProvider.getApplicationContext<Context>())
        current = tmp.newFolder("current-location")
        Settings.putString(DownloadSettings.KEY_DOWNLOAD_SAVE_SCHEME, "file")
        Settings.putString(DownloadSettings.KEY_DOWNLOAD_SAVE_AUTHORITY, null)
        Settings.putString(DownloadSettings.KEY_DOWNLOAD_SAVE_PATH, current.toURI().rawPath)
        Settings.putString(DownloadSettings.KEY_DOWNLOAD_SAVE_QUERY, null)
        Settings.putString(DownloadSettings.KEY_DOWNLOAD_SAVE_FRAGMENT, null)
    }

    @After
    fun tearDown() {
        for (key in listOf(
            DownloadSettings.KEY_DOWNLOAD_SAVE_SCHEME,
            DownloadSettings.KEY_DOWNLOAD_SAVE_AUTHORITY,
            DownloadSettings.KEY_DOWNLOAD_SAVE_PATH,
        )) Settings.putString(key, null)
    }

    private fun resolved(storedUri: String?): File? = DownloadDirs.resolveRootDir(storedUri)?.file?.canonicalFile

    @Test
    fun aStoredFileRoot_isUsed_evenAfterTheLocationSettingChanged() {
        val old = tmp.newFolder("old location")

        assertEquals(old.canonicalFile, resolved(old.toURI().toString()))
    }

    @Test
    fun noStoredRoot_fallsBackToTheCurrentLocation() {
        assertEquals(current.canonicalFile, resolved(null))
        assertEquals(current.canonicalFile, resolved(""))
    }

    @Test
    fun aStoredRootThatIsNotAFile_fallsBackToTheCurrentLocation() {
        // Only rows from before v1.16.2 can hold a SAF root; their pages are in the app directory anyway.
        assertEquals(
            current.canonicalFile,
            resolved("content://com.android.externalstorage.documents/tree/primary%3ADownload"),
        )
        assertEquals(current.canonicalFile, resolved("not a uri at all"))
    }
}
