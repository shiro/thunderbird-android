package com.fsck.k9.mailstore

import app.k9mail.legacy.mailstore.MessageStore
import app.k9mail.legacy.mailstore.MessageStoreManager
import com.fsck.k9.mail.FetchProfile
import com.fsck.k9.mail.MessageDownloadState
import com.fsck.k9.mail.internet.MimeMessage
import java.util.Locale
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.android.account.LegacyAccountManager
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.core.common.mail.Flag
import net.thunderbird.feature.account.AccountId

private const val TAG = "ExistingSmimeMessageDecryptor"
private val SMIME_MIME_TYPES = setOf("application/pkcs7-mime", "application/x-pkcs7-mime")

/**
 * Returns `true` if this is a completely downloaded S/MIME message that is still stored encrypted, i.e. it hasn't been
 * decrypted yet or decrypting it failed.
 */
fun LocalMessage.isStoredSmimeEncrypted(): Boolean {
    return mimeType.orEmpty().lowercase(Locale.ROOT) in SMIME_MIME_TYPES && isSet(Flag.X_DOWNLOADED_FULL)
}

/**
 * Decrypts S/MIME messages that were stored encrypted, e.g. because they were downloaded before an S/MIME key was
 * configured or no key was available at the time. Decrypted messages replace the stored ones in place, keeping their
 * ID and flags. Must not be called on the main thread.
 */
class ExistingSmimeMessageDecryptor(
    private val accountManager: LegacyAccountManager,
    private val localStoreProvider: LocalStoreProvider,
    private val messageStoreManager: MessageStoreManager,
    private val saveMessageDataCreator: SaveMessageDataCreator,
    private val smimeMessageDecryptor: SmimeMessageDecryptor,
    private val logger: Logger,
) {
    /**
     * Decrypts all stored encrypted messages of the account. Runs when a key is chosen, not on app start.
     */
    fun decryptExistingMessages(accountId: AccountId) {
        val keyAlias = accountManager.findById(accountId)?.smimeKeyAlias ?: return
        val localStore = localStoreProvider.getInstance(accountId)
        val messageStore = messageStoreManager.getMessageStore(accountId)

        var decryptedCount = 0
        for ((folderId, messageServerId) in findEncryptedMessages(localStore)) {
            if (decryptStoredMessage(localStore, messageStore, folderId, messageServerId, keyAlias)) decryptedCount++
        }

        logger.info(TAG) { "Decrypted $decryptedCount stored S/MIME messages" }
        if (decryptedCount > 0) localStore.notifyChange()
    }

    /**
     * Decrypts a message that is still stored encrypted when it's opened. Messages that aren't stored completely, or
     * that are already decrypted, aren't touched.
     */
    fun decryptOpenedMessage(accountId: AccountId, folderId: Long, messageServerId: String) {
        val keyAlias = accountManager.findById(accountId)?.smimeKeyAlias ?: return
        val localStore = localStoreProvider.getInstance(accountId)
        val messageStore = messageStoreManager.getMessageStore(accountId)

        if (decryptStoredMessage(localStore, messageStore, folderId, messageServerId, keyAlias)) {
            localStore.notifyChange()
        }
    }

    /**
     * Returns `true` if the stored message was decrypted and saved.
     */
    private fun decryptStoredMessage(
        localStore: LocalStore,
        messageStore: MessageStore,
        folderId: Long,
        messageServerId: String,
        keyAlias: String,
    ): Boolean {
        return try {
            val folder = localStore.getFolder(folderId).apply { open() }
            val localMessage = folder.getMessage(messageServerId)
            if (localMessage == null || !localMessage.isStoredSmimeEncrypted()) {
                false
            } else {
                folder.fetch(listOf(localMessage), FetchProfile().apply { add(FetchProfile.Item.BODY) }, null)
                val message = localMessage.toMimeMessage()
                val decrypted = smimeMessageDecryptor.decrypt(message, keyAlias)
                if (decrypted) {
                    val messageData = saveMessageDataCreator.createSaveMessageData(message, MessageDownloadState.FULL)
                    messageStore.saveRemoteMessage(folderId, messageServerId, messageData)
                }
                decrypted
            }
        } catch (e: MessagingException) {
            logger.warn(tag = TAG, throwable = e) { "Failed to load stored S/MIME message" }
            false
        }
    }

    // LocalMessage caches values like the MIME type from the database, so it can't be modified and saved again.
    private fun LocalMessage.toMimeMessage(): MimeMessage {
        val localMessage = this
        return MimeMessage().apply {
            localMessage.headers.forEach { addRawHeader(it.name, "${it.name}: ${it.value}") }
            body = localMessage.body
            uid = localMessage.uid
            internalDate = localMessage.internalDate
            setFlags(localMessage.flags, true)
        }
    }

    private fun findEncryptedMessages(localStore: LocalStore): List<Pair<Long, String>> {
        return localStore.database.execute(false) { db ->
            db.rawQuery(
                """
                SELECT messages.folder_id, messages.uid FROM messages
                JOIN folders ON folders.id = messages.folder_id
                WHERE messages.empty = 0 AND messages.deleted = 0 AND folders.local_only = 0
                AND LOWER(messages.mime_type) IN ('application/pkcs7-mime', 'application/x-pkcs7-mime')
                AND messages.flags LIKE '%X_DOWNLOADED_FULL%'
                """.trimIndent(),
                null,
            ).use { cursor ->
                buildList {
                    while (cursor.moveToNext()) add(cursor.getLong(0) to cursor.getString(1))
                }
            }
        }
    }
}
