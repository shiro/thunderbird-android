package net.thunderbird.feature.push.internal

import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.AccountIdFactory
import org.koin.android.ext.android.inject
import org.unifiedpush.android.connector.FailedReason
import org.unifiedpush.android.connector.PushService
import org.unifiedpush.android.connector.data.PushMessage
import org.unifiedpush.android.connector.data.PushEndpoint as UnifiedPushEndpoint

/**
 * Receives endpoints and push messages from the distributor. The registration instance is the account ID.
 *
 * Messages are decrypted by the connector (RFC 8291). Work is handed to WorkManager because the process may have been
 * started just for this message.
 */
internal class UnifiedPushService : PushService() {
    private val manager: UnifiedPushManager by inject()

    override fun onNewEndpoint(endpoint: UnifiedPushEndpoint, instance: String) {
        val accountId = instance.toAccountIdOrNull() ?: return
        val keys = endpoint.pubKeySet
        if (keys == null) {
            // The server can't encrypt its messages without keys
            manager.onRegistrationFailed(accountId)
            return
        }
        manager.onNewEndpoint(accountId, PushEndpoint(url = endpoint.url, p256dh = keys.pubKey, auth = keys.auth))
    }

    override fun onMessage(message: PushMessage, instance: String) {
        val accountId = instance.toAccountIdOrNull() ?: return
        manager.onMessage(accountId, message.content, message.decrypted)
    }

    override fun onRegistrationFailed(reason: FailedReason, instance: String) {
        val accountId = instance.toAccountIdOrNull() ?: return
        manager.onRegistrationFailed(accountId)
    }

    override fun onTempUnavailable(instance: String) {
        val accountId = instance.toAccountIdOrNull() ?: return
        manager.onTempUnavailable(accountId)
    }

    override fun onUnregistered(instance: String) {
        val accountId = instance.toAccountIdOrNull() ?: return
        manager.onUnregistered(accountId)
    }

    private fun String.toAccountIdOrNull(): AccountId? = runCatching { AccountIdFactory.of(this) }.getOrNull()
}
