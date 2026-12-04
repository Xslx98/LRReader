package com.lanraragi.reader.security

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.lanraragi.reader.security.AppLockPatternWriter.Outcome
import com.lanraragi.reader.server.SecureCredentialStore
import com.lanraragi.reader.settings.AppLockGate
import com.lanraragi.reader.settings.SecuritySettings
import com.lanraragi.reader.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.Cipher

/**
 * The set-pattern screen's writes: off the caller's thread, finished even when
 * the screen that asked is gone, and with the state that must follow them.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], application = android.app.Application::class)
class AppLockPatternWriterTest {

    private val scheduler = TestCoroutineScheduler()

    /** Stands in for Dispatchers.Default: nothing runs on it until the test lets it. */
    private val worker = StandardTestDispatcher(scheduler, name = "worker")

    /** Stands in for the app scope: outlives any screen. */
    private val appScope = CoroutineScope(SupervisorJob())

    private val writer = AppLockPatternWriter(appScope, worker)

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        Settings.initialize(ctx)
        SecureCredentialStore.initializeForTesting(ctx.getSharedPreferences("pattern_writer_test", Context.MODE_PRIVATE))
        AppLockGate.resetForTesting()
    }

    @After
    fun tearDown() {
        appScope.cancel()
        SecureCredentialStore.clear()
        AppLockGate.resetForTesting()
    }

    private fun <T> kotlinx.coroutines.Deferred<T>.settle(): T {
        scheduler.advanceUntilIdle()
        assertTrue("the write answered", isCompleted)
        @Suppress("OPT_IN_USAGE")
        return getCompleted()
    }

    @Test
    fun a_save_runs_on_the_worker_not_in_the_callers_frame() {
        val pending = writer.savePlain("0123")
        // An inline write would already have stored it.
        assertFalse(SecuritySettings.hasPattern())

        assertEquals(Outcome.Saved(keystoreBound = false), pending.settle())
        assertTrue(SecuritySettings.verifyPattern("0123"))
        assertFalse(SecuritySettings.getEnableFingerprint())
    }

    @Test
    fun a_clear_finishes_with_its_relock_reset_after_the_screen_is_gone() {
        AppLockCredentials.setPattern("0123")
        AppLockGate.stashResumeIntent(Intent("resume"))
        val screen = CoroutineScope(Job())
        var answered = false
        screen.launch(UnconfinedTestDispatcher(scheduler)) { writer.clear().await(); answered = true }

        // The screen closes before the write ran.
        screen.cancel()
        scheduler.advanceUntilIdle()

        assertFalse(answered)
        assertFalse("the pattern is cleared anyway", SecuritySettings.hasPattern())
        assertNull("no re-lock is left pending", AppLockGate.consumeResumeIntent())
    }

    @Test
    fun an_unavailable_store_saves_nothing_and_says_so() {
        SecureCredentialStore.simulateStorageUnavailableForTesting()

        assertEquals(Outcome.StorageFailed, writer.savePlain("0123").settle())
        assertEquals(Outcome.StorageFailed, writer.clear().settle())
    }

    @Test
    fun a_failed_keystore_binding_falls_back_to_the_plain_hash() {
        // Never initialised: encrypting with it throws, as a broken binding does.
        val broken = Cipher.getInstance("AES/GCM/NoPadding")

        val outcome = writer.saveBound("0123", broken, fingerprintRequested = true).settle()

        assertEquals(Outcome.Saved(keystoreBound = false), outcome)
        assertTrue(SecuritySettings.verifyPattern("0123"))
        assertFalse("fingerprint unlock needs a bound pattern", SecuritySettings.getEnableFingerprint())
    }

    @Test
    fun a_binding_is_prepared_on_the_worker_and_answers_null_when_the_keystore_fails() {
        // No AndroidKeyStore under Robolectric: generating the key throws, as on a broken device keystore.
        val pending = writer.prepareBinding()
        assertFalse("not run in the caller's frame", pending.isCompleted)

        assertNull(pending.settle())
    }

    @Test
    fun a_plain_save_after_a_failed_binding_still_stores_the_pattern() {
        assertEquals(Outcome.Saved(keystoreBound = false), writer.savePlain("0123", dropKeystoreKey = true).settle())
        assertTrue(SecuritySettings.verifyPattern("0123"))
    }

    /** Audit 2026-10-06f R3: the lock screen switches fingerprint unlock off for an unbound pattern. */
    @Test
    fun an_unbound_pattern_never_turns_fingerprint_unlock_on() {
        assertFalse(AppLockPatternWriter.fingerprintUnlockAfterSave(requested = true, keystoreBound = false))
        assertFalse(AppLockPatternWriter.fingerprintUnlockAfterSave(requested = false, keystoreBound = false))
    }

    @Test
    fun a_bound_pattern_follows_the_checkbox() {
        assertTrue(AppLockPatternWriter.fingerprintUnlockAfterSave(requested = true, keystoreBound = true))
        assertFalse(AppLockPatternWriter.fingerprintUnlockAfterSave(requested = false, keystoreBound = true))
    }
}
