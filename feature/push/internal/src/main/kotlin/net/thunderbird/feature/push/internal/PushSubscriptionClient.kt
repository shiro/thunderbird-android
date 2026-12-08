package net.thunderbird.feature.push.internal

import com.fsck.k9.backend.BackendManager
import com.fsck.k9.backend.api.PushSubscriptionKeys
import com.fsck.k9.backend.api.PushVerification
import net.thunderbird.feature.account.AccountId

/**
 * The mail server side of push subscriptions. See [com.fsck.k9.backend.api.Backend.createPushSubscription].
 */
internal interface PushSubscriptionClient {
    fun create(accountId: AccountId, deviceClientId: String, endpoint: PushEndpoint): String
    fun verify(accountId: AccountId, verification: PushVerification, expiresAtMillis: Long): Long?
    fun renew(accountId: AccountId, subscriptionId: String, expiresAtMillis: Long): Long?
    fun destroy(accountId: AccountId, subscriptionId: String)
    fun parseVerification(accountId: AccountId, payload: String): PushVerification?
}

internal class BackendPushSubscriptionClient(private val backendManager: BackendManager) : PushSubscriptionClient {
    override fun create(accountId: AccountId, deviceClientId: String, endpoint: PushEndpoint): String {
        val keys = PushSubscriptionKeys(p256dh = endpoint.p256dh, auth = endpoint.auth)
        return backendManager.getBackend(accountId).createPushSubscription(deviceClientId, endpoint.url, keys)
    }

    override fun verify(accountId: AccountId, verification: PushVerification, expiresAtMillis: Long): Long? {
        return backendManager.getBackend(accountId).verifyPushSubscription(
            subscriptionId = verification.pushSubscriptionId,
            verificationCode = verification.verificationCode,
            expiresAtMillis = expiresAtMillis,
        )
    }

    override fun renew(accountId: AccountId, subscriptionId: String, expiresAtMillis: Long): Long? {
        return backendManager.getBackend(accountId).renewPushSubscription(subscriptionId, expiresAtMillis)
    }

    override fun destroy(accountId: AccountId, subscriptionId: String) {
        backendManager.getBackend(accountId).destroyPushSubscription(subscriptionId)
    }

    override fun parseVerification(accountId: AccountId, payload: String): PushVerification? {
        return backendManager.getBackend(accountId).parsePushVerification(payload)
    }
}
