package com.lanraragi.reader.security

import android.util.Log
import com.lanraragi.reader.ServiceRegistry
import com.lanraragi.reader.server.LRRSecureStorageUnavailableException
import com.lanraragi.reader.settings.AppLockGate
import com.lanraragi.reader.settings.SecuritySettings
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import javax.crypto.Cipher

/**
 * Saves and clears the app-lock pattern for the set-pattern screen.
 *
 * Saving hashes the pattern (PBKDF2, 10,000 rounds plus a keystore HMAC, or
 * 200,000 rounds without one) and writes encrypted preferences, too slow for
 * the main thread. Each write runs on [dispatcher] in [scope], the app scope,
 * so it and the state that must follow it (the re-lock reset after a clear,
 * the plain-hash fallback after a failed keystore binding) finish even when
 * the screen that asked is closed or recreated meanwhile. The caller only
 * reacts to the [Outcome] (close, toast, error dialog) while it is still there.
 */
class AppLockPatternWriter(
    private val scope: CoroutineScope = ServiceRegistry.coroutineModule.applicationScope,
    private val dispatcher: CoroutineDispatcher = Dispatchers.Default,
) {

    sealed interface Outcome {
        /** Stored; [keystoreBound] says whether fingerprint unlock can use it. */
        data class Saved(val keystoreBound: Boolean) : Outcome

        /** The secure store could not be written; nothing changed. */
        data object StorageFailed : Outcome
    }

    /** Removes the pattern and fingerprint unlock, and drops any pending re-lock. */
    fun clear(): Deferred<Outcome> = write {
        SecuritySettings.setPattern("")
        SecuritySettings.putEnableFingerprint(false)
        // The user just cleared it: a pending re-lock would bounce them to a
        // lock prompt that no pattern can answer.
        AppLockGate.reset()
        Outcome.Saved(keystoreBound = false)
    }

    /** Stores [pattern] as a plain PBKDF2 hash; fingerprint unlock stays off (it needs a bound pattern). */
    fun savePlain(pattern: String): Deferred<Outcome> = write { storePlain(pattern) }

    /**
     * Stores [pattern] encrypted with the [cipher] a BiometricPrompt
     * authenticated, with fingerprint unlock as [fingerprintRequested] says.
     * When that fails for another reason than the store, the keystore key is
     * dropped and the pattern stored as a plain hash instead.
     */
    fun saveBound(pattern: String, cipher: Cipher, fingerprintRequested: Boolean): Deferred<Outcome> = write {
        try {
            AppLockCredentials.setPatternWithCipher(pattern, cipher)
            SecuritySettings.putEnableFingerprint(fingerprintUnlockAfterSave(fingerprintRequested, keystoreBound = true))
            Outcome.Saved(keystoreBound = true)
        } catch (e: LRRSecureStorageUnavailableException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Failed to set pattern with cipher, falling back to PBKDF2", e)
            AppLockCredentials.deletePatternKeystoreKey()
            storePlain(pattern)
        }
    }

    private fun storePlain(pattern: String): Outcome {
        SecuritySettings.setPattern(pattern)
        SecuritySettings.putEnableFingerprint(false)
        return Outcome.Saved(keystoreBound = false)
    }

    private fun write(block: () -> Outcome): Deferred<Outcome> = scope.async(dispatcher) {
        try {
            block()
        } catch (e: LRRSecureStorageUnavailableException) {
            Log.e(TAG, "Secure storage unavailable; the pattern was not changed", e)
            Outcome.StorageFailed
        }
    }

    companion object {
        private const val TAG = "AppLockPatternWriter"

        /**
         * Fingerprint unlock needs the pattern bound to the keystore key: the lock
         * screen only unlocks with a cipher that decrypts it. Saving it on for an
         * unbound pattern (prompt cancelled, keystore failure) only made the next
         * lock screen switch it off again (audit 2026-10-06f R3).
         */
        @JvmStatic
        fun fingerprintUnlockAfterSave(requested: Boolean, keystoreBound: Boolean): Boolean =
            requested && keystoreBound
    }
}
