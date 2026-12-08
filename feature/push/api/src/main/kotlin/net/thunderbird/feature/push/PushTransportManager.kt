package net.thunderbird.feature.push

import kotlinx.coroutines.flow.Flow
import net.thunderbird.feature.account.AccountId

/**
 * Chooses how push messages reach an account: through a push service the user has installed (UnifiedPush), so the
 * app needs no connection of its own, or through a direct connection to the mail server.
 */
interface PushTransportManager {
    /**
     * Emits whenever the result of [isExternalPushActive] or [observeStatus] may have changed.
     */
    val changes: Flow<Unit>

    /**
     * Whether push for this account currently arrives through the push service (subscription verified and not
     * expired). Such an account doesn't need a direct connection.
     */
    fun isExternalPushActive(accountId: AccountId): Boolean

    /**
     * Since when push for this account has been arriving through the push service, or `null` if it isn't (see
     * [isExternalPushActive]). A renewal restarts the time.
     */
    fun externalPushActiveSinceMillis(accountId: AccountId): Long?

    /**
     * Sets the accounts that want push and whose server supports push subscriptions. Subscriptions of other accounts
     * are removed.
     */
    fun setPushAccounts(accountIds: Set<AccountId>)

    /**
     * Removes the account's push subscription from the server. Call this before the account or its server settings
     * are removed. Blocks while talking to the server.
     */
    fun removeAccount(accountId: AccountId)

    /**
     * The push transport of the account, or `null` if the account doesn't use push or its server doesn't support push
     * subscriptions.
     */
    fun observeStatus(accountId: AccountId): Flow<PushTransportStatus?>
}

sealed interface PushTransportStatus {
    data class UnifiedPush(val distributorName: String) : PushTransportStatus
    data object DirectConnection : PushTransportStatus
    data object DirectConnectionNoDistributor : PushTransportStatus
}
