package com.lanraragi.reader.ui.scene

import android.content.Context
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import com.lanraragi.reader.R
import com.lanraragi.reader.dao.ServerProfile
import com.lanraragi.reader.server.ServerSession
import com.lanraragi.reader.client.api.LRRUrlHelper

/**
 * Extracted dialog construction for [ServerListScene].
 * Builds add/edit/delete/options dialogs for server profiles,
 * delegating business logic to [ServerListViewModel].
 *
 * This is a stateless helper — constructed with context references
 * and the ViewModel, then called to show dialogs.
 */
internal class ServerListDialogHelper(
    private val contextProvider: () -> Context?,
    private val activityProvider: () -> FragmentActivity?,
    private val stringProvider: (Int) -> String,
    private val stringFormatProvider: (Int, Any) -> String,
    private val viewModel: ServerListViewModel
) {

    // -------------------------------------------------------------------------
    // Profile options (long-press)
    // -------------------------------------------------------------------------

    fun showProfileOptions(
        profile: ServerProfile,
        position: Int,
        onEdit: (ServerProfile, Int) -> Unit
    ) {
        val ctx = contextProvider() ?: return

        val options = arrayOf(
            stringProvider(R.string.lrr_edit_server),
            stringProvider(R.string.lrr_delete_server)
        )

        AlertDialog.Builder(ctx)
            .setTitle(profile.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> onEdit(profile, position)
                    1 -> showDeleteConfirmation(profile)
                }
            }
            .show()
    }

    // -------------------------------------------------------------------------
    // Delete confirmation
    // -------------------------------------------------------------------------

    fun showDeleteConfirmation(profile: ServerProfile) {
        val ctx = contextProvider() ?: return

        AlertDialog.Builder(ctx)
            .setTitle(R.string.lrr_delete_server)
            .setMessage(stringFormatProvider(R.string.lrr_delete_server_confirm, profile.name))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                viewModel.deleteProfile(profile)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // -------------------------------------------------------------------------
    // Edit dialog
    // -------------------------------------------------------------------------

    fun showEditDialog(profile: ServerProfile, position: Int) {
        val ctx = contextProvider() ?: return

        val dialogView = LayoutInflater.from(ctx).inflate(R.layout.dialog_edit_server, null)
        val nameEdit = dialogView.findViewById<TextInputEditText>(R.id.edit_server_name)
        val urlEdit = dialogView.findViewById<TextInputEditText>(R.id.edit_server_url)
        val apiKeyEdit = dialogView.findViewById<TextInputEditText>(R.id.edit_api_key)
        val apiKeyLayout = dialogView.findViewById<TextInputLayout>(R.id.til_api_key)
        val removeKeyCheckbox = dialogView.findViewById<MaterialCheckBox>(R.id.checkbox_remove_api_key)
        val cleartextRow = dialogView.findViewById<LinearLayout>(R.id.cleartext_row)
        val cleartextCheckbox = dialogView.findViewById<MaterialCheckBox>(R.id.checkbox_allow_cleartext)

        // Pre-fill current values. The stored key is never put into the
        // field (audit 2026-11-30 F-04): blank keeps it, the checkbox removes it.
        nameEdit.setText(profile.name)
        urlEdit.setText(profile.url)
        val hasStoredKey = ServerSession.getApiKeyForProfile(profile.id) != null
        if (hasStoredKey) {
            apiKeyLayout.helperText = stringProvider(R.string.lrr_api_key_kept_helper)
            removeKeyCheckbox.visibility = View.VISIBLE
        }
        cleartextCheckbox.isChecked = profile.allowCleartext
        showCleartextRowForHttp(urlEdit, cleartextRow)

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.lrr_edit_server)
            .setView(dialogView)
            .setPositiveButton(R.string.lrr_edit_server_save, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        // Prevent keyboard from resizing the underlying Activity layout
        val activity = activityProvider()
        val originalSoftInputMode: Int = if (activity?.window != null) {
            val mode = activity.window.attributes.softInputMode
            activity.window.setSoftInputMode(
                WindowManager.LayoutParams.SOFT_INPUT_ADJUST_NOTHING
            )
            mode
        } else {
            WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN
        }

        dialog.setOnDismissListener {
            activity?.window?.setSoftInputMode(originalSoftInputMode)
        }

        dialog.show()

        // Override positive button to add validation
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val newName = nameEdit.text?.toString()?.trim().orEmpty()
            val newUrl = urlEdit.text?.toString()?.trim().orEmpty()
            val typedKey = apiKeyEdit.text?.toString()?.trim().orEmpty()

            if (newName.isEmpty()) {
                nameEdit.error = stringProvider(R.string.name_is_empty)
                return@setOnClickListener
            }
            if (newUrl.isEmpty()) {
                urlEdit.error = stringProvider(R.string.lrr_server_url_empty)
                return@setOnClickListener
            }

            val normalizedInput = LRRUrlHelper.normalizeUrl(newUrl)

            // Keeping the stored key is not allowed for another server (host, port or base path).
            val newKey = editedApiKey(typedKey, removeKeyCheckbox.isChecked)
            if (newKey == null && hasStoredKey && !LRRUrlHelper.sameServerAddress(profile.url, normalizedInput)) {
                apiKeyEdit.error = stringProvider(R.string.lrr_api_key_needed_for_new_address)
                // The error text shows only on the focused field; the URL field has focus here.
                apiKeyEdit.requestFocus()
                return@setOnClickListener
            }

            // Validate cleartext consent for explicit http:// URLs
            if (normalizedInput.lowercase().startsWith("http://")
                && !cleartextCheckbox.isChecked
            ) {
                Toast.makeText(ctx, R.string.lrr_allow_cleartext_required, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }

            // Consent = the checkbox only (shown/required for explicit http://).
            val profileAllowCleartext = cleartextCheckbox.isChecked

            // Disable button during connection test
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            Toast.makeText(ctx, R.string.lrr_test_connection, Toast.LENGTH_SHORT).show()

            viewModel.testAndSaveEditedProfile(
                profile = profile,
                position = position,
                newName = newName,
                newUrl = normalizedInput,
                newKey = newKey,
                allowCleartext = profileAllowCleartext
            )
        }

        // Store dialog ref so Scene can dismiss on EditSaved event
        currentEditDialog = dialog
        currentEditUrlEdit = urlEdit
    }

    // -------------------------------------------------------------------------
    // Add dialog
    // -------------------------------------------------------------------------

    fun showAddDialog() {
        val ctx = contextProvider() ?: return

        val dialogView = LayoutInflater.from(ctx).inflate(R.layout.dialog_edit_server, null)
        val nameEdit = dialogView.findViewById<TextInputEditText>(R.id.edit_server_name)
        val urlEdit = dialogView.findViewById<TextInputEditText>(R.id.edit_server_url)
        val apiKeyEdit = dialogView.findViewById<TextInputEditText>(R.id.edit_api_key)
        val cleartextRow = dialogView.findViewById<LinearLayout>(R.id.cleartext_row)
        val cleartextCheckbox = dialogView.findViewById<MaterialCheckBox>(R.id.checkbox_allow_cleartext)

        cleartextCheckbox.isChecked = false
        showCleartextRowForHttp(urlEdit, cleartextRow)

        val dialog = AlertDialog.Builder(ctx)
            .setTitle(R.string.lrr_add_server)
            .setView(dialogView)
            .setPositiveButton(R.string.lrr_save_and_connect, null)
            .setNegativeButton(android.R.string.cancel, null)
            .create()

        dialog.show()

        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val name = nameEdit.text?.toString()?.trim().orEmpty()
            val url = urlEdit.text?.toString()?.trim().orEmpty()
            val apiKey = apiKeyEdit.text?.toString()?.trim().orEmpty()

            if (name.isEmpty()) {
                nameEdit.error = stringProvider(R.string.name_is_empty)
                return@setOnClickListener
            }
            if (url.isEmpty()) {
                urlEdit.error = stringProvider(R.string.lrr_server_url_empty)
                return@setOnClickListener
            }

            val normalizedInput = LRRUrlHelper.normalizeUrl(url)
            val isHttpUrl = normalizedInput.lowercase().startsWith("http://")
            if (isHttpUrl && !cleartextCheckbox.isChecked) {
                Toast.makeText(ctx, R.string.lrr_allow_cleartext_required, Toast.LENGTH_LONG).show()
                return@setOnClickListener
            }
            // Consent = the checkbox only. Scheme-less/https input leaves it
            // unchecked, so cleartext is NOT opted in — the fallback gate then
            // refuses a WAN HTTP downgrade instead of leaking the key. (A LAN
            // HTTP resolution is still admitted; the gate exempts LAN.)
            val profileAllowCleartext = cleartextCheckbox.isChecked

            // Disable button during connection test
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).isEnabled = false
            Toast.makeText(ctx, R.string.lrr_test_connection, Toast.LENGTH_SHORT).show()

            viewModel.testAndAddProfile(
                name = name,
                normalizedUrl = normalizedInput,
                apiKey = apiKey,
                allowCleartext = profileAllowCleartext
            )
        }

        // Store dialog ref so Scene can dismiss on ProfileAdded event
        currentAddDialog = dialog
    }

    // -------------------------------------------------------------------------
    // Reauth dialog
    // -------------------------------------------------------------------------

    fun showReauthDialog(prompt: ReauthPrompt.Text) {
        val ctx = contextProvider() ?: return
        val builder = AlertDialog.Builder(ctx)
            .setTitle(prompt.title)
            .setMessage(prompt.message)
            .setPositiveButton(android.R.string.ok, null)
        CredentialResetDialog.offerResetIfStuck(builder, ctx).show()
    }

    fun showSecureStorageErrorDialog() {
        val ctx = contextProvider() ?: return
        CredentialResetDialog.showSecureStorageError(ctx)
    }

    // -------------------------------------------------------------------------
    // Dialog references for Scene event handling
    // -------------------------------------------------------------------------

    /** Current edit dialog, so the Scene can dismiss it on EditSaved. */
    var currentEditDialog: AlertDialog? = null
        private set

    /** URL edit field in current edit dialog, for updating resolved URL. */
    var currentEditUrlEdit: TextInputEditText? = null
        private set

    /** Current add dialog, so the Scene can dismiss it on ProfileAdded. */
    var currentAddDialog: AlertDialog? = null
        private set

    /**
     * The key change the edit dialog asks for: typed text replaces the stored
     * key, a blank field with "remove" ticked removes it (""), a blank field
     * alone keeps it (null).
     */
    private fun editedApiKey(typedKey: String, removeChecked: Boolean): String? = when {
        typedKey.isNotEmpty() -> typedKey
        removeChecked -> ""
        else -> null
    }

    /** Shows the cleartext-consent row while [urlEdit] holds an `http://` address. */
    private fun showCleartextRowForHttp(urlEdit: TextInputEditText, cleartextRow: View) {
        fun update(text: CharSequence?) {
            val isHttp = text?.toString()?.trim().orEmpty().lowercase().startsWith("http://")
            cleartextRow.visibility = if (isHttp) View.VISIBLE else View.GONE
        }
        update(urlEdit.text)
        urlEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) = update(s)
        })
    }

    fun clearDialogRefs() {
        currentEditDialog = null
        currentEditUrlEdit = null
        currentAddDialog = null
    }
}
