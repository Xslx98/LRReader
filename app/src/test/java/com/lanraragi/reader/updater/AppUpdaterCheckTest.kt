package com.lanraragi.reader.updater

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.BuildConfig
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.settings.UpdateSettings
import com.lanraragi.reader.stubNetworkModule
import com.lanraragi.reader.updater.AppUpdater.UpdateResult
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/**
 * Audit 2026-12-18 T-27 / N-G3: [AppUpdater.update], the check behind the
 * start-up prompt and Settings → About. An automatic check runs at most once
 * a day and never offers the version the user chose to skip; a manual check
 * always asks and always offers. Where the release comes from (mirror, then
 * GitHub) is [AppUpdaterMirrorTest]'s; here one interceptor answers both.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AppUpdaterCheckTest {

    @get:Rule
    val appState = AppStateResetRule()

    /** Tag the update servers report; null = both are unreachable. */
    private var latestTag: String? = NEWER
    private val requests = AtomicInteger(0)

    @Before
    fun setUp() {
        val context: Context = ApplicationProvider.getApplicationContext()
        Settings.initialize(context)
        Settings.getPreferences().edit().clear().commit()
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                requests.incrementAndGet()
                val tag = latestTag ?: throw IOException("unreachable (test)")
                Response.Builder()
                    .request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body("""{"tag_name":"$tag","assets":[]}""".toResponseBody("application/json".toMediaType()))
                    .build()
            }
            .build()
        ServiceRegistry.initializeForTest(coroutine = null, network = stubNetworkModule(client))
    }

    private fun check(manual: Boolean): UpdateResult = runBlocking { AppUpdater.update(manual) }

    private fun offered(result: UpdateResult) = (result as? UpdateResult.NewerAvailable)?.release?.tagName

    @Test
    fun anAutomaticCheck_offersANewerRelease_thenStaysQuietForADay() {
        assertEquals(NEWER, offered(check(manual = false)))
        assertEquals(1, requests.get())

        assertEquals(UpdateResult.Skipped, check(manual = false))
        assertEquals("a throttled check asks nobody", 1, requests.get())

        // More than a day later it asks again.
        UpdateSettings.putUpdateTime(System.currentTimeMillis() - DAY_MS - 1_000)
        assertEquals(NEWER, offered(check(manual = false)))
        assertEquals(2, requests.get())
    }

    @Test
    fun aManualCheck_ignoresTheDailyThrottle_andTheSkippedVersion() {
        UpdateSettings.putUpdateTime(System.currentTimeMillis())
        UpdateSettings.putSkipUpdateVersion(NEWER_CODE)

        assertEquals(NEWER, offered(check(manual = true)))
    }

    @Test
    fun anAutomaticCheck_neverOffersTheVersionTheUserSkipped_butOffersTheNextOne() {
        UpdateSettings.putSkipUpdateVersion(NEWER_CODE)
        assertEquals(UpdateResult.Skipped, check(manual = false))
        assertEquals(1, requests.get())

        UpdateSettings.putUpdateTime(0)
        latestTag = "v99.0.1"
        assertEquals("v99.0.1", offered(check(manual = false)))
    }

    @Test
    fun theInstalledVersion_anOlderOne_andAnUnreadableTag_areAllUpToDate() {
        for (tag in listOf("v${BuildConfig.VERSION_NAME}", "v0.0.1", "nightly")) {
            latestTag = tag
            assertEquals(tag, UpdateResult.UpToDate, check(manual = true))
        }
        // An answered check counts for the throttle even without an update.
        assertEquals(UpdateResult.Skipped, check(manual = false))
    }

    @Test
    fun aFailedCheck_isReported_andDoesNotUseUpTheDay() {
        latestTag = null
        assertEquals(UpdateResult.NetworkError, check(manual = false))

        latestTag = NEWER
        assertEquals(NEWER, offered(check(manual = false)))
    }

    private companion object {
        const val NEWER = "v99.0.0"
        const val NEWER_CODE = 990_000
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
