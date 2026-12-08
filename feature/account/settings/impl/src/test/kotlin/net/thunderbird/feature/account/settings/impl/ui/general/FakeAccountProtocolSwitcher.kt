package net.thunderbird.feature.account.settings.impl.ui.general

import net.thunderbird.core.android.account.AccountProtocolSwitcher
import net.thunderbird.feature.account.AccountId

internal class FakeAccountProtocolSwitcher(
    private val endpoint: String? = null,
    private val pending: Boolean = false,
    private val imapValid: Boolean = true,
) : AccountProtocolSwitcher {
    var switchedToJmap: String? = null
    var switchedToImap = false

    override suspend fun detectEndpoint(accountId: AccountId) = endpoint
    override suspend fun validateEndpoint(accountId: AccountId, serverUrl: String) = serverUrl == endpoint
    override suspend fun validateImapSettings(accountId: AccountId) = imapValid
    override suspend fun hasPendingChanges(accountId: AccountId) = pending
    override suspend fun switchToJmap(accountId: AccountId, serverUrl: String) {
        switchedToJmap = serverUrl
    }

    override suspend fun switchToImap(accountId: AccountId) {
        switchedToImap = true
    }
}
