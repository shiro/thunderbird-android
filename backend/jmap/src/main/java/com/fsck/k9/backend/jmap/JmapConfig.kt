package com.fsck.k9.backend.jmap

import kotlinx.coroutines.flow.Flow

data class JmapConfig(
    val username: String,
    val password: String,
    val baseUrl: String?,
    /** Account ID to use. If `null`, the primary mail account from the JMAP session is used. */
    val accountId: String? = null,
    /**
     * Returns whether only subscribed mailboxes should be shown. Evaluated on every folder list refresh so that a
     * changed setting takes effect without recreating the backend.
     */
    val isSubscribedFoldersOnly: () -> Boolean = { false },
    /** Push ping interval in minutes; the account's IDLE refresh setting. A change reconnects the push connection. */
    val pingIntervalMinutesFlow: Flow<Int>,
)
