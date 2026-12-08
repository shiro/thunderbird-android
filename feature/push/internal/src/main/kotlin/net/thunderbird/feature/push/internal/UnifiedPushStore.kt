package net.thunderbird.feature.push.internal

import android.content.Context
import androidx.core.content.edit
import java.util.UUID
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.AccountIdFactory

internal enum class SubscriptionStatus {
    /** Waiting for the distributor to provide an endpoint. */
    REGISTERING,

    /** Subscription created, waiting for the server's verification message. */
    VERIFYING,

    /** Subscription verified; push arrives through UnifiedPush. */
    ACTIVE,

    /** Registration or subscription failed; retried on the next renewal or endpoint change. */
    FAILED,
}

internal data class SubscriptionState(
    val status: SubscriptionStatus,
    val sinceMillis: Long,
    val subscriptionId: String? = null,
    val expiresAtMillis: Long? = null,
)

internal data class PushEndpoint(
    val url: String,
    val p256dh: String,
    val auth: String,
)

/**
 * Device-local UnifiedPush state. Kept out of the account settings so endpoints and keys are never exported.
 */
internal interface UnifiedPushStore {
    var pushAccounts: Set<AccountId>
    var isPromptDeclined: Boolean

    /** The chosen distributor; unlike the connector's saved distributor, kept after it was uninstalled. */
    var chosenDistributor: String?

    fun getDeviceClientId(accountId: AccountId): String
    fun getState(accountId: AccountId): SubscriptionState?
    fun setState(accountId: AccountId, state: SubscriptionState?)
    fun getEndpoint(accountId: AccountId): PushEndpoint?
    fun setEndpoint(accountId: AccountId, endpoint: PushEndpoint?)
    fun isTemporarilyUnavailable(accountId: AccountId): Boolean
    fun setTemporarilyUnavailable(accountId: AccountId, unavailable: Boolean)

    /** Removes everything stored for the account, including its device client ID. */
    fun removeAccount(accountId: AccountId)
}

private const val PREFS_NAME = "unifiedpush"
private const val KEY_PUSH_ACCOUNTS = "pushAccounts"
private const val KEY_PROMPT_DECLINED = "promptDeclined"
private const val KEY_CHOSEN_DISTRIBUTOR = "chosenDistributor"
private const val KEY_DEVICE_CLIENT_ID = "deviceClientId"
private const val KEY_STATUS = "status"
private const val KEY_SINCE = "since"
private const val KEY_SUBSCRIPTION_ID = "subscriptionId"
private const val KEY_EXPIRES = "expires"
private const val KEY_ENDPOINT_URL = "endpointUrl"
private const val KEY_ENDPOINT_P256DH = "endpointP256dh"
private const val KEY_ENDPOINT_AUTH = "endpointAuth"
private const val KEY_TEMPORARILY_UNAVAILABLE = "temporarilyUnavailable"

internal class SharedPreferencesUnifiedPushStore(context: Context) : UnifiedPushStore {
    private val preferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override var pushAccounts: Set<AccountId>
        get() = preferences.getStringSet(KEY_PUSH_ACCOUNTS, null).orEmpty().map { AccountIdFactory.of(it) }.toSet()
        set(value) = preferences.edit { putStringSet(KEY_PUSH_ACCOUNTS, value.map { it.toString() }.toSet()) }

    override var isPromptDeclined: Boolean
        get() = preferences.getBoolean(KEY_PROMPT_DECLINED, false)
        set(value) = preferences.edit { putBoolean(KEY_PROMPT_DECLINED, value) }

    override var chosenDistributor: String?
        get() = preferences.getString(KEY_CHOSEN_DISTRIBUTOR, null)
        set(value) = preferences.edit { putOrRemove(KEY_CHOSEN_DISTRIBUTOR, value) }

    @Synchronized
    override fun getDeviceClientId(accountId: AccountId): String {
        val key = accountId.key(KEY_DEVICE_CLIENT_ID)
        return preferences.getString(key, null) ?: UUID.randomUUID().toString().also { deviceClientId ->
            preferences.edit { putString(key, deviceClientId) }
        }
    }

    override fun getState(accountId: AccountId): SubscriptionState? {
        val status = preferences.getString(accountId.key(KEY_STATUS), null)
            ?.let { name -> SubscriptionStatus.entries.firstOrNull { it.name == name } }
            ?: return null
        return SubscriptionState(
            status = status,
            sinceMillis = preferences.getLong(accountId.key(KEY_SINCE), 0),
            subscriptionId = preferences.getString(accountId.key(KEY_SUBSCRIPTION_ID), null),
            expiresAtMillis = accountId.key(KEY_EXPIRES).takeIf { preferences.contains(it) }
                ?.let { preferences.getLong(it, 0) },
        )
    }

    override fun setState(accountId: AccountId, state: SubscriptionState?) {
        preferences.edit {
            if (state == null) {
                remove(accountId.key(KEY_STATUS))
                remove(accountId.key(KEY_SINCE))
                remove(accountId.key(KEY_SUBSCRIPTION_ID))
                remove(accountId.key(KEY_EXPIRES))
            } else {
                putString(accountId.key(KEY_STATUS), state.status.name)
                putLong(accountId.key(KEY_SINCE), state.sinceMillis)
                putOrRemove(accountId.key(KEY_SUBSCRIPTION_ID), state.subscriptionId)
                if (state.expiresAtMillis == null) {
                    remove(accountId.key(KEY_EXPIRES))
                } else {
                    putLong(accountId.key(KEY_EXPIRES), state.expiresAtMillis)
                }
            }
        }
    }

    @Suppress("ReturnCount")
    override fun getEndpoint(accountId: AccountId): PushEndpoint? {
        return PushEndpoint(
            url = preferences.getString(accountId.key(KEY_ENDPOINT_URL), null) ?: return null,
            p256dh = preferences.getString(accountId.key(KEY_ENDPOINT_P256DH), null) ?: return null,
            auth = preferences.getString(accountId.key(KEY_ENDPOINT_AUTH), null) ?: return null,
        )
    }

    override fun setEndpoint(accountId: AccountId, endpoint: PushEndpoint?) {
        preferences.edit {
            putOrRemove(accountId.key(KEY_ENDPOINT_URL), endpoint?.url)
            putOrRemove(accountId.key(KEY_ENDPOINT_P256DH), endpoint?.p256dh)
            putOrRemove(accountId.key(KEY_ENDPOINT_AUTH), endpoint?.auth)
        }
    }

    override fun isTemporarilyUnavailable(accountId: AccountId): Boolean {
        return preferences.getBoolean(accountId.key(KEY_TEMPORARILY_UNAVAILABLE), false)
    }

    override fun setTemporarilyUnavailable(accountId: AccountId, unavailable: Boolean) {
        preferences.edit { putBoolean(accountId.key(KEY_TEMPORARILY_UNAVAILABLE), unavailable) }
    }

    override fun removeAccount(accountId: AccountId) {
        val prefix = accountId.key("")
        preferences.edit {
            preferences.all.keys.filter { it.startsWith(prefix) }.forEach { remove(it) }
        }
    }

    private fun AccountId.key(name: String) = "$this.$name"

    private fun android.content.SharedPreferences.Editor.putOrRemove(key: String, value: String?) {
        if (value == null) remove(key) else putString(key, value)
    }
}
