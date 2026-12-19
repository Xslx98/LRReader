package com.lanraragi.reader.updater

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.apkSignedBy
import com.lanraragi.reader.installedAppSignedBy
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * [ApkSigner.matchesInstalled] against the package manager: the downloaded
 * update is compared with the certificate the running app is signed with
 * (audit SEC-12, ruling R21).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = Application::class)
class ApkSignerInstalledTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val context = ApplicationProvider.getApplicationContext<Application>()

    private fun installedAppSignedBy(certificate: String) = context.installedAppSignedBy(certificate)

    private fun downloadedApkSignedBy(certificate: String): File =
        tmp.newFile("update.apk").also { context.apkSignedBy(it, certificate) }

    @Test
    fun `an update signed like the installed app matches`() {
        installedAppSignedBy("release-key")

        assertTrue(ApkSigner.matchesInstalled(context, downloadedApkSignedBy("release-key")))
    }

    @Test
    fun `an update signed by another key does not match`() {
        installedAppSignedBy("release-key")

        assertFalse(ApkSigner.matchesInstalled(context, downloadedApkSignedBy("someone-else")))
    }

    @Test
    fun `a file the package manager cannot read as an APK does not match`() {
        installedAppSignedBy("release-key")

        assertFalse(ApkSigner.matchesInstalled(context, tmp.newFile("not-an.apk")))
    }
}
