package com.fsck.k9.ui.settings.account

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.os.Looper
import android.security.KeyChain
import android.util.AttributeSet
import androidx.preference.Preference
import com.fsck.k9.ui.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * Lets the user pick the private key from the Android system key store (KeyChain) that is used to decrypt
 * S/MIME encrypted messages. Picking a key also grants this app access to it and decrypts already stored messages.
 * When a key is already set, the user can choose a different key or remove it.
 */
class SmimeKeyPreference
@JvmOverloads
constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : Preference(context, attrs) {

    override fun onSetInitialValue(defaultValue: Any?) {
        updateSummary(getPersistedString(null))
    }

    override fun onClick() {
        val activity = context.findActivity() ?: return
        val currentAlias = getPersistedString(null)?.takeIf { it.isNotEmpty() }
        if (currentAlias == null) {
            choosePrivateKey(activity, currentAlias = null)
        } else {
            MaterialAlertDialogBuilder(activity)
                .setTitle(R.string.account_settings_crypto_smime_key)
                .setMessage(currentAlias)
                .setPositiveButton(R.string.account_settings_crypto_smime_key_change) { _, _ ->
                    choosePrivateKey(activity, currentAlias)
                }
                .setNeutralButton(R.string.account_settings_crypto_smime_key_remove) { _, _ ->
                    removeKey()
                }
                .setNegativeButton(android.R.string.cancel, null)
                .show()
        }
    }

    private fun choosePrivateKey(activity: Activity, currentAlias: String?) {
        KeyChain.choosePrivateKeyAlias(activity, { alias ->
            if (alias != null) {
                Handler(Looper.getMainLooper()).post {
                    persistString(alias)
                    updateSummary(alias)
                }
            }
        }, null, null, null, -1, currentAlias)
    }

    private fun removeKey() {
        // An empty value clears the key; the settings data store ignores null values.
        persistString("")
        updateSummary(null)
    }

    private fun updateSummary(alias: String?) {
        summary = alias?.takeIf { it.isNotEmpty() }
            ?: context.getString(R.string.account_settings_crypto_smime_key_none)
    }

    private tailrec fun Context.findActivity(): Activity? = when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findActivity()
        else -> null
    }
}
