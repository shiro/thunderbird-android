package com.fsck.k9.backend.api

interface BackendPusherCallback {
    fun onPushEvent(folderServerId: String)
    fun onPushError(exception: Exception)
    suspend fun onPushNotSupported()

    /**
     * Whether the push connection currently delivers changes. Reported on every change, so that folders covered by
     * push don't need periodic checks while it does. Pushers that never report it keep the periodic checks (IMAP:
     * changes between a push sync and the next IDLE aren't reported).
     */
    fun onPushHealthChanged(healthy: Boolean) = Unit
}
