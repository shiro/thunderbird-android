package com.fsck.k9.controller.push

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.push.PushTransportManager
import net.thunderbird.feature.push.PushTransportStatus

/** No account uses UnifiedPush unless [activeSinceMillis] says so. */
class FakePushTransportManager(
    var activeSinceMillis: Map<AccountId, Long> = emptyMap(),
) : PushTransportManager {
    override val changes: Flow<Unit> = emptyFlow()

    override fun isExternalPushActive(accountId: AccountId) = accountId in activeSinceMillis

    override fun externalPushActiveSinceMillis(accountId: AccountId) = activeSinceMillis[accountId]

    override fun setPushAccounts(accountIds: Set<AccountId>) = Unit

    override fun removeAccount(accountId: AccountId) = Unit

    override fun observeStatus(accountId: AccountId): Flow<PushTransportStatus?> = flowOf(null)
}
