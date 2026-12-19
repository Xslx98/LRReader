package com.lanraragi.reader

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.diagnostics.Redactor
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.server.ServerCapabilityCache
import com.lanraragi.reader.server.ServerTrust
import com.lanraragi.reader.server.TankoubonSupportGate
import org.junit.rules.ExternalResource

/**
 * Resets the process-wide state a Robolectric sandbox carries from one test
 * class to the next, before and after each test: the [ServiceRegistry]
 * (no modules installed), an empty in-memory [SecureCredentialStore],
 * [ServerTrust], [ServerCapabilityCache], [TankoubonSupportGate] and the download roots the
 * [Redactor] learned from DownloadSettings. A test then installs what it
 * needs in its own setUp. Use it in new Robolectric tests:
 *
 * ```
 * @get:Rule val appState = AppStateResetRule()
 * ```
 */
class AppStateResetRule : ExternalResource() {

    override fun before() = reset()

    override fun after() = reset()

    private fun reset() {
        ServiceRegistry.initializeForTest(coroutine = null)
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        SecureCredentialStore.initializeForTesting(prefs)
        ServerTrust.resetForTesting()
        ServerCapabilityCache.clear()
        TankoubonSupportGate.clear()
        Redactor.clearDownloadRoots()
    }

    private companion object {
        const val PREFS = "app_state_reset_rule"
    }
}
