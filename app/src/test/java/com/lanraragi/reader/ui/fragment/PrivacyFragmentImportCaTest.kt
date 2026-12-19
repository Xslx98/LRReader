package com.lanraragi.reader.ui.fragment

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.AppStateResetRule
import com.lanraragi.reader.R
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.Settings
import com.lanraragi.reader.awaitUntil
import com.lanraragi.reader.module.CoroutineModule
import com.lanraragi.reader.server.ServerTrust
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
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
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowToast
import java.io.InputStream
import java.util.concurrent.atomic.AtomicLong

/**
 * Privacy settings, "import CA certificate": the picked file is read through
 * the content resolver, an oversized one is refused without being read whole
 * (audit C27 phase 2), and a certificate file ends up trusted.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PrivacyFragmentImportCaTest {

    @get:Rule val appState = AppStateResetRule()

    private val context = ApplicationProvider.getApplicationContext<Application>()
    private lateinit var controller: ActivityController<AppCompatActivity>
    private lateinit var fragment: PrivacyFragment

    @Before
    fun setUp() {
        Settings.initialize(context)
        context.getSharedPreferences("server_trust", Context.MODE_PRIVATE).edit().clear().commit()
        ServiceRegistry.initializeForTest(coroutine = CoroutineModule())
        controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.AppTheme)
        controller.setup()
        fragment = PrivacyFragment()
        controller.get().supportFragmentManager.beginTransaction()
            .add(android.R.id.content, fragment)
            .commitNow()
        ShadowLooper.idleMainLooper()
    }

    /** The user taps the entry and picks [uri] in the system file picker. */
    private fun pickFile(uri: Uri) {
        fragment.findPreference<Preference>("import_ca_certificate")!!.performClick()
        val picker = shadowOf(controller.get()).nextStartedActivityForResult
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, picker.intent.action)
        shadowOf(controller.get()).receiveResult(picker.intent, Activity.RESULT_OK, Intent().setData(uri))
        ShadowLooper.idleMainLooper()
    }

    private fun awaitToast(text: String) =
        awaitUntil(message = "expected the toast \"$text\", last was \"${ShadowToast.getTextOfLatestToast()}\"") {
            ShadowToast.getTextOfLatestToast() == text
        }

    @Test(timeout = 30_000)
    fun `a certificate file is imported and trusted`() {
        val ca = HeldCertificate.Builder().certificateAuthority(0).build()
        val uri = Uri.parse("content://picker/ca.pem")
        shadowOf(context.contentResolver).registerInputStream(uri, ca.certificatePem().byteInputStream())

        pickFile(uri)

        awaitToast(context.getString(R.string.import_ca_done, 1))
        assertEquals(listOf(ca.certificate), ServerTrust.importedCas())
    }

    @Test(timeout = 30_000)
    fun `an oversized file is refused without being read whole`() {
        val read = AtomicLong()
        val huge = object : InputStream() {
            private var left = HUGE_BYTES
            override fun read(): Int = throw UnsupportedOperationException("read in blocks")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (left <= 0) return -1
                val n = minOf(len.toLong(), left).toInt()
                left -= n
                read.addAndGet(n.toLong())
                return n
            }
        }
        val uri = Uri.parse("content://picker/huge.bin")
        shadowOf(context.contentResolver).registerInputStream(uri, huge)

        pickFile(uri)

        awaitToast(context.getString(R.string.import_ca_failed))
        assertTrue(
            "read ${read.get()} of $HUGE_BYTES bytes: the cap is ${ServerTrust.MAX_IMPORT_BYTES} plus one block",
            read.get() <= ServerTrust.MAX_IMPORT_BYTES + BLOCK,
        )
        assertEquals(emptyList<Any>(), ServerTrust.importedCas())
    }

    private companion object {
        const val HUGE_BYTES = 4L * 1024 * 1024
        const val BLOCK = 8192
    }
}
