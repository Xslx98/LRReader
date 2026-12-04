/*
 * Copyright 2016 Hippo Seven
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.lanraragi.reader.ui

import android.content.Context
import android.os.Bundle
import android.util.Log
import android.view.MenuItem
import android.view.View
import android.widget.CheckBox
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat
import androidx.activity.OnBackPressedCallback
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.withStarted
import kotlinx.coroutines.launch
import com.lanraragi.reader.R
import com.lanraragi.reader.appwidget.ContinueReadingWidget
import com.lanraragi.reader.security.AppLockPatternWriter
import com.lanraragi.reader.settings.PatternConfirmFlow
import com.lanraragi.reader.settings.SecuritySettings
import com.lanraragi.framework.util.ViewUtils
import com.lanraragi.framework.widget.lockpattern.LockPatternView
import com.lanraragi.reader.shortcuts.ContinueReadingShortcut

class SetSecurityActivity : ToolbarActivity(), View.OnClickListener {

    companion object {
        private const val TAG = "SetSecurityActivity"

        @JvmStatic
        fun canAuthenticateBiometric(context: Context): Boolean {
            val biometricManager = BiometricManager.from(context)
            return biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
                BiometricManager.BIOMETRIC_SUCCESS
        }

    }

    private var mPatternView: LockPatternView? = null
    private var mCancel: View? = null
    private var mSet: View? = null
    private var mFingerprint: CheckBox? = null
    private var mTip: TextView? = null
    private val confirmFlow = PatternConfirmFlow()
    private val writer = AppLockPatternWriter()
    private val saver = SingleSave(lifecycleScope, onBusyChanged = { busy ->
        mSet?.isEnabled = !busy
        mCancel?.isEnabled = !busy
        // The write finishes without the screen; staying until it answers
        // keeps its result (close, or the storage error) visible.
        holdBack.isEnabled = busy
    })
    private val holdBack = object : OnBackPressedCallback(false) {
        override fun handleOnBackPressed() = Unit
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_set_security)
        setNavigationIcon(R.drawable.v_arrow_left_dark_x24)

        mPatternView = ViewUtils.requireView(this, R.id.pattern_view) as LockPatternView
        mCancel = ViewUtils.requireView(this, R.id.cancel)
        mSet = ViewUtils.requireView(this, R.id.set)
        mFingerprint = ViewUtils.requireView(this, R.id.fingerprint_checkbox) as CheckBox
        mTip = ViewUtils.requireView(this, R.id.tip) as TextView

        // Pattern is stored as a hash and cannot be recovered for display.
        // The view starts empty regardless of whether a pattern was previously set.

        val fingerprint = mFingerprint
        if (fingerprint != null && canAuthenticateBiometric(this)) {
            fingerprint.visibility = View.VISIBLE
            fingerprint.isChecked = SecuritySettings.getEnableFingerprint()
        }

        mCancel?.setOnClickListener(this)
        mSet?.setOnClickListener(this)
        onBackPressedDispatcher.addCallback(this, holdBack)
    }

    override fun onDestroy() {
        super.onDestroy()
        mPatternView = null
        if (isFinishing) refreshLockDependentSurfaces()
    }

    /**
     * The continue-reading widget and launcher shortcut hide titles while an
     * app lock is set; redraw them now that the lock may have changed.
     */
    private fun refreshLockDependentSurfaces() {
        ContinueReadingWidget.refreshSafely()
        ContinueReadingShortcut.refreshInBackground()
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                if (!saver.busy) finish()
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onClick(v: View) {
        if (v === mCancel) {
            finish()
        } else if (v === mSet) {
            val patternView = mPatternView ?: return
            if (mFingerprint != null) {
                when (val step = confirmFlow.onSet(patternView.cellSize, patternView.patternString)) {
                    PatternConfirmFlow.Step.Clear -> savePattern("")
                    is PatternConfirmFlow.Step.Save -> savePattern(step.pattern)
                    PatternConfirmFlow.Step.TooShort -> rejectDraw(patternView, R.string.set_pattern_too_short)
                    PatternConfirmFlow.Step.ConfirmNext -> {
                        patternView.clearPattern()
                        showTip(R.string.set_pattern_confirm)
                    }
                    PatternConfirmFlow.Step.Mismatch -> {
                        rejectDraw(patternView, R.string.set_pattern_mismatch)
                        showTip(R.string.set_pattern_protection_tip)
                    }
                }
            }
        }
    }

    /** Swaps the tip without changing its height, so the pattern grid does not move between draws. */
    private fun showTip(text: Int) {
        val tip = mTip ?: return
        tip.minHeight = maxOf(tip.minHeight, tip.height)
        tip.setText(text)
    }

    private fun rejectDraw(patternView: LockPatternView, message: Int) {
        patternView.displayMode = LockPatternView.DisplayMode.Wrong
        Toast.makeText(this, getString(message), Toast.LENGTH_SHORT).show()
    }

    private fun savePattern(security: String) {
        if (security.isEmpty()) {
            // Clearing the pattern — no biometric needed
            saver.run(start = { writer.clear() }, then = { outcome -> onSaved(outcome, fingerprintRequested = false) })
            return
        }

        // Check if strong biometrics are available for KeyStore binding
        if (canUseKeystoreBinding()) {
            setPatternWithKeystoreBinding(security)
        } else {
            // No biometrics: PBKDF2-only flow
            setPatternPbkdf2Only(security)
        }
    }

    /** Closes the screen after a save, or explains why nothing was saved. */
    private fun onSaved(outcome: AppLockPatternWriter.Outcome, fingerprintRequested: Boolean) {
        when (outcome) {
            AppLockPatternWriter.Outcome.StorageFailed -> showStorageErrorDialog()
            is AppLockPatternWriter.Outcome.Saved -> {
                if (fingerprintRequested && !outcome.keystoreBound) {
                    Toast.makeText(this, R.string.security_fingerprint_not_bound, Toast.LENGTH_LONG).show()
                }
                finish()
            }
        }
    }

    private fun canUseKeystoreBinding(): Boolean {
        val biometricManager = BiometricManager.from(this)
        return biometricManager.canAuthenticate(BiometricManager.Authenticators.BIOMETRIC_STRONG) ==
            BiometricManager.BIOMETRIC_SUCCESS
    }

    private fun fingerprintRequested(security: String): Boolean {
        val fingerprint = mFingerprint
        return fingerprint != null && fingerprint.isVisible && fingerprint.isChecked && security.isNotEmpty()
    }

    private fun setPatternPbkdf2Only(security: String, dropKeystoreKey: Boolean = false) {
        val requested = fingerprintRequested(security)
        saver.run(
            start = { writer.savePlain(security, dropKeystoreKey) },
            then = { outcome -> onSaved(outcome, requested) },
        )
    }

    /**
     * Creates the keystore key off the main thread, then asks the
     * BiometricPrompt to bind the pattern to it. The prompt waits until the
     * screen is started: one created after the screen stopped (the user left
     * while the key was made) is dropped without a callback.
     */
    private fun setPatternWithKeystoreBinding(security: String) {
        saver.run(start = { writer.prepareBinding() }, then = { cipher ->
            if (cipher == null) {
                setPatternPbkdf2Only(security)
            } else {
                lifecycleScope.launch { lifecycle.withStarted { promptForBinding(security, cipher) } }
            }
        })
    }

    private fun promptForBinding(security: String, cipher: javax.crypto.Cipher) {
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(this, executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    val authCipher = result.cryptoObject?.cipher
                    if (authCipher == null) {
                        Log.e(TAG, "BiometricPrompt returned null cipher")
                        setPatternPbkdf2Only(security)
                        return
                    }
                    saveBoundPattern(security, authCipher)
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    if (errorCode == BiometricPrompt.ERROR_USER_CANCELED ||
                        errorCode == BiometricPrompt.ERROR_NEGATIVE_BUTTON ||
                        errorCode == BiometricPrompt.ERROR_CANCELED) {
                        // User cancelled — fall back to PBKDF2-only silently
                        setPatternPbkdf2Only(security)
                    } else {
                        Toast.makeText(this@SetSecurityActivity, errString, Toast.LENGTH_SHORT).show()
                        setPatternPbkdf2Only(security, dropKeystoreKey = true)
                    }
                }

                override fun onAuthenticationFailed() {
                    // Biometric didn't match — user can retry via the prompt
                }
            })

        val promptInfo = BiometricPrompt.PromptInfo.Builder()
            .setTitle(getString(R.string.settings_privacy_pattern_protection_title))
            .setDescription(getString(R.string.biometric_prompt_pattern_set))
            .setNegativeButtonText(getString(android.R.string.cancel))
            .build()

        prompt.authenticate(promptInfo, BiometricPrompt.CryptoObject(cipher))
    }

    /** Stores [security] encrypted with the cipher the prompt authenticated (plain hash when that fails). */
    private fun saveBoundPattern(security: String, authCipher: javax.crypto.Cipher) {
        val requested = fingerprintRequested(security)
        saver.run(
            start = { writer.saveBound(security, authCipher, requested) },
            then = { outcome -> onSaved(outcome, requested) },
        )
    }

    private fun showStorageErrorDialog() {
        AlertDialog.Builder(this)
            .setTitle(R.string.lrr_keystore_failed_title)
            .setMessage(R.string.lrr_secure_storage_write_failed)
            .setPositiveButton(android.R.string.ok, null)
            .show()
    }
}
