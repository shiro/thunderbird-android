package com.fsck.k9.backend.api

import com.fsck.k9.mail.BodyFactory
import com.fsck.k9.mail.Message
import com.fsck.k9.mail.Part
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.core.common.mail.Flag
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter

interface Backend {
    val supportsFlags: Boolean
    val supportsExpunge: Boolean
    val supportsMove: Boolean
    val supportsCopy: Boolean
    val supportsUpload: Boolean
    val supportsTrashFolder: Boolean
    val supportsSearchByDate: Boolean
    val supportsFolderSubscriptions: Boolean
    val isPushCapable: Boolean

    @Throws(MessagingException::class)
    fun refreshFolderList(): FolderPathDelimiter?

    // TODO: Add a way to cancel the sync process
    fun sync(folderServerId: String, syncConfig: SyncConfig, listener: SyncListener)

    @Throws(MessagingException::class)
    fun downloadMessage(syncConfig: SyncConfig, folderServerId: String, messageServerId: String)

    @Throws(MessagingException::class)
    fun downloadMessageStructure(folderServerId: String, messageServerId: String)

    @Throws(MessagingException::class)
    suspend fun downloadCompleteMessage(folderServerId: String, messageServerId: String)

    @Throws(MessagingException::class)
    fun setFlag(folderServerId: String, messageServerIds: List<String>, flag: Flag, newState: Boolean)

    @Throws(MessagingException::class)
    fun markAllAsRead(folderServerId: String)

    @Throws(MessagingException::class)
    fun expunge(folderServerId: String)

    @Throws(MessagingException::class)
    fun deleteMessages(folderServerId: String, messageServerIds: List<String>)

    @Throws(MessagingException::class)
    fun deleteAllMessages(folderServerId: String)

    @Throws(MessagingException::class)
    fun moveMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>?

    @Throws(MessagingException::class)
    fun moveMessagesAndMarkAsRead(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>?

    @Throws(MessagingException::class)
    fun copyMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>?

    @Throws(MessagingException::class)
    fun search(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): List<String>

    @Throws(MessagingException::class)
    fun fetchPart(folderServerId: String, messageServerId: String, part: Part, bodyFactory: BodyFactory)

    @Throws(MessagingException::class)
    fun findByMessageId(folderServerId: String, messageId: String): String?

    @Throws(MessagingException::class)
    fun uploadMessage(folderServerId: String, message: Message): String?

    @Throws(MessagingException::class)
    fun sendMessage(message: Message)

    fun createPusher(callback: BackendPusherCallback): BackendPusher

    /**
     * Whether the [BackendPusher] needs the permission to schedule exact alarms. Push is only gated on that
     * permission for backends that return `true`.
     */
    val pushRequiresExactAlarms: Boolean
        get() = false

    /**
     * Asks the server which folders changed since the last check, so that unchanged folders don't need to be synced.
     *
     * @return The folders to sync, or `null` if this isn't supported. Then all folders need to be synced.
     */
    @Throws(MessagingException::class)
    fun detectChangedFolders(): FolderChanges? = null

    /**
     * Whether the server can post changes to a Web Push endpoint (e.g. JMAP PushSubscription, RFC 8620 §7.2), using
     * [createPushSubscription], [verifyPushSubscription], [renewPushSubscription] and [destroyPushSubscription].
     */
    val supportsPushSubscriptions: Boolean
        get() = false

    /**
     * Asks the server to post changes to [url], encrypted with [keys]. Earlier subscriptions with the same
     * [deviceClientId] are replaced. The server then posts a verification message to [url] (see
     * [parsePushVerification]); the subscription is only active after [verifyPushSubscription].
     *
     * @return The ID of the new subscription.
     */
    @Throws(MessagingException::class)
    fun createPushSubscription(deviceClientId: String, url: String, keys: PushSubscriptionKeys): String {
        throw UnsupportedOperationException("Push subscriptions are not supported")
    }

    /**
     * Activates a subscription and asks the server to keep it until [expiresAtMillis].
     *
     * @return The expiry time set by the server (it may shorten it), or `null` if the subscription doesn't expire.
     */
    @Throws(MessagingException::class)
    fun verifyPushSubscription(subscriptionId: String, verificationCode: String, expiresAtMillis: Long): Long? {
        throw UnsupportedOperationException("Push subscriptions are not supported")
    }

    /**
     * Extends a verified subscription until [expiresAtMillis].
     *
     * @return The expiry time set by the server (it may shorten it), or `null` if the subscription doesn't expire.
     */
    @Throws(MessagingException::class)
    fun renewPushSubscription(subscriptionId: String, expiresAtMillis: Long): Long? {
        throw UnsupportedOperationException("Push subscriptions are not supported")
    }

    @Throws(MessagingException::class)
    fun destroyPushSubscription(subscriptionId: String) {
        throw UnsupportedOperationException("Push subscriptions are not supported")
    }

    /**
     * Returns the verification contained in a decrypted push message, or `null` if it's another message (e.g. a
     * change notification).
     */
    fun parsePushVerification(payload: String): PushVerification? = null

    /**
     * Whether [createFolder], [renameFolder] and [deleteFolder] are supported.
     */
    val supportsFolderManagement: Boolean
        get() = false

    /**
     * Creates a folder on the server.
     *
     * The local folder list is not updated. Call [refreshFolderList] afterwards.
     *
     * @param name The name of the new folder (not a path).
     * @param parentFolderServerId The server ID of the parent folder, or `null` to create a top-level folder.
     */
    @Throws(MessagingException::class)
    fun createFolder(name: String, parentFolderServerId: String?) {
        throw UnsupportedOperationException("Folder management is not supported")
    }

    /**
     * Renames a folder on the server. The folder keeps its parent.
     *
     * The local folder list is not updated. Call [refreshFolderList] afterwards.
     *
     * @param newName The new name of the folder (not a path).
     */
    @Throws(MessagingException::class)
    fun renameFolder(folderServerId: String, newName: String) {
        throw UnsupportedOperationException("Folder management is not supported")
    }

    /**
     * Deletes a folder on the server.
     *
     * The local folder list is not updated. Call [refreshFolderList] afterwards.
     */
    @Throws(MessagingException::class)
    fun deleteFolder(folderServerId: String) {
        throw UnsupportedOperationException("Folder management is not supported")
    }
}
