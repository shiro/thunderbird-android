package net.thunderbird.core.android.account

import net.thunderbird.feature.account.AccountId

/**
 * Converts an existing account between IMAP/POP3 and JMAP.
 */
interface AccountProtocolSwitcher {
    /**
     * Tries to find a working JMAP endpoint using the account's credentials. Returns the server URL or `null`.
     */
    suspend fun detectEndpoint(accountId: AccountId): String?

    /**
     * Checks whether [serverUrl] is a working JMAP endpoint for the account's credentials.
     */
    suspend fun validateEndpoint(accountId: AccountId, serverUrl: String): Boolean

    /**
     * Checks whether the incoming and outgoing IMAP/SMTP settings that [switchToImap] will use are working.
     */
    suspend fun validateImapSettings(accountId: AccountId): Boolean

    /**
     * Returns `true` if the account has unsent messages in the Outbox or pending commands not yet sent to the server.
     */
    suspend fun hasPendingChanges(accountId: AccountId): Boolean

    /**
     * Switches the account to JMAP, discarding all locally cached data and pending commands, and starts a sync.
     *
     * The previous incoming and outgoing server settings are kept so [switchToImap] can restore them.
     */
    suspend fun switchToJmap(accountId: AccountId, serverUrl: String)

    /**
     * Switches a JMAP account back to IMAP, discarding all locally cached data and pending commands, and starts a sync.
     *
     * Restores the server settings saved by [switchToJmap]; if there are none, settings are derived from the JMAP URL.
     */
    suspend fun switchToImap(accountId: AccountId)
}
