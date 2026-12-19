package com.lanraragi.reader.ui.dialog

import android.content.DialogInterface
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.apkSignedBy
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.installedAppSignedBy
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.sha256Hex
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.updater.GhReleaseAsset
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import com.lanraragi.reader.Settings
import com.lanraragi.reader.settings.UpdateSettings
import com.lanraragi.reader.updater.GhRelease
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowDialog
import org.robolectric.shadows.ShadowLooper
import java.io.File

/**
 * Unit tests for [UpdateDialog] button wiring. Robolectric inflates the AppCompat
 * AlertDialog against the app's [R.style.AppTheme]; the dialog is posted to the main
 * looper via ContextCompat.getMainExecutor, so tests idle the looper before asserting.
 *
 * Skip-version is reset to 0 around each test (key is private; reset via the public setter).
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class UpdateDialogTest {

    @get:Rule val appState = AppStateResetRule()

    private lateinit var controller: ActivityController<AppCompatActivity>
    private lateinit var activity: AppCompatActivity

    @Before
    fun setUp() {
        Settings.initialize(ApplicationProvider.getApplicationContext())
        UpdateSettings.putSkipUpdateVersion(0)
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        activity = controller.get()
        activity.setTheme(R.style.AppTheme)
        controller.create().start().resume()
    }

    @After
    fun tearDown() {
        UpdateSettings.putSkipUpdateVersion(0)
        controller.close()
        File(activity.cacheDir, "updates").deleteRecursively()
    }

    // ── Download, then the signer check before the installer ──

    private val apk = ByteArray(4_096) { (it % 127).toByte() }
    private val downloaded get() = File(activity.cacheDir, "updates/LRReader-v1.99.0.apk")

    /**
     * Taps "update" on a release whose APK the (stubbed) network serves
     * intact, with the installed app signed by "release-key" and the
     * downloaded file by [apkSigner].
     */
    private fun downloadUpdateSignedBy(apkSigner: String) {
        val servesTheApk = OkHttpClient.Builder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(apk.toResponseBody())
                    .build()
            }
            .build()
        ServiceRegistry.initializeForTest(coroutine = CoroutineModule(), network = stubNetworkModule(servesTheApk))
        activity.installedAppSignedBy("release-key")
        activity.apkSignedBy(downloaded, apkSigner)
        val digest = sha256Hex(apk)
        val release = GhRelease(
            tagName = "v1.99.0", name = "v1.99.0",
            assets = listOf(
                GhReleaseAsset(
                    name = "LRReader-v1.99.0.apk",
                    browserDownloadUrl = "https://github.com/Xslx98/LRReader/releases/download/v1.99.0/LRReader-v1.99.0.apk",
                    size = apk.size.toLong(), digest = "sha256:$digest",
                )
            ),
        )
        UpdateDialog.showUpdateDialog(activity, release)
        ShadowLooper.idleMainLooper()
        (ShadowDialog.getLatestDialog() as AlertDialog).getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        ShadowLooper.idleMainLooper()
    }

    private fun awaitDialogSaying(message: String) {
        awaitUntil(message = "no dialog said \"$message\"") {
            val shown = ShadowDialog.getLatestDialog()?.findViewById<TextView>(android.R.id.message)?.text?.toString()
            shown == message
        }
    }

    @Test(timeout = 30_000)
    fun anUpdateSignedByAnotherKeyIsDeletedAndNeverReachesTheInstaller() {
        downloadUpdateSignedBy("someone-else")

        awaitDialogSaying(activity.getString(R.string.update_signer_mismatch))
        assertFalse("the foreign APK must not stay in the cache", downloaded.exists())
        assertNull(shadowOf(activity).nextStartedActivity)
    }

    @Test(timeout = 30_000)
    fun anUpdateSignedLikeTheAppGoesOnToTheInstallStep() {
        downloadUpdateSignedBy("release-key")

        // Installing from this app is not allowed yet on a fresh device: that is the next question.
        awaitDialogSaying(activity.getString(R.string.update_install_permission_needed))
        assertTrue(downloaded.isFile)
    }

    @Test
    fun ignoreButtonPersistsSkipVersion() {
        // tagName v1.99.0 → versionCode 19900 (> 0, distinct from the default 0)
        val release = GhRelease(tagName = "v1.99.0", name = "v1.99.0", body = "release notes")
        assertEquals(19900, release.versionCode)

        UpdateDialog.showUpdateDialog(activity, release)
        ShadowLooper.idleMainLooper() // flush the getMainExecutor post that builds + shows the dialog

        val dialog = ShadowDialog.getLatestDialog() as AlertDialog
        dialog.getButton(DialogInterface.BUTTON_NEUTRAL)?.performClick()
        ShadowLooper.idleMainLooper() // AlertController dispatches button clicks via a Handler message

        assertEquals(19900, UpdateSettings.getSkipUpdateVersion())
    }
}
