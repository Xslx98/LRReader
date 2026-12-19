package com.lanraragi.reader.updater

import android.app.Application
import android.content.pm.PackageInfo
import android.content.pm.Signature
import android.content.pm.SigningInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadow.api.Shadow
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
    private val packages = shadowOf(context.packageManager)

    private fun signedBy(certificate: String): SigningInfo =
        Shadow.newInstanceOf(SigningInfo::class.java).also {
            shadowOf(it).setSignatures(arrayOf(Signature(certificate.toByteArray())))
        }

    private fun installedAppSignedBy(certificate: String) {
        packages.getInternalMutablePackageInfo(context.packageName).signingInfo = signedBy(certificate)
    }

    private fun downloadedApkSignedBy(certificate: String): File {
        val apk = tmp.newFile("update.apk")
        packages.setPackageArchiveInfo(
            apk.path,
            PackageInfo().apply {
                packageName = context.packageName
                signingInfo = signedBy(certificate)
            },
        )
        return apk
    }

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
