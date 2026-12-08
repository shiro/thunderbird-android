package com.fsck.k9.backend.jmap

import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.common.exception.MessagingException
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.common.entity.Mailbox
import rs.ltt.jmap.common.entity.SetError
import rs.ltt.jmap.common.method.call.mailbox.SetMailboxMethodCall
import rs.ltt.jmap.common.method.response.mailbox.SetMailboxMethodResponse
import rs.ltt.jmap.common.util.Patches

private const val TAG = "CommandFolderManagement"
private const val CREATION_ID = "new-mailbox"

internal class CommandFolderManagement(
    private val jmapClient: JmapClient,
    private val accountId: String,
    private val logger: Logger,
) {
    fun createFolder(name: String, parentFolderServerId: String?): String {
        validateName(name)
        logger.debug(tag = TAG) { "Creating mailbox" }

        val mailbox = Mailbox.builder()
            .name(name)
            .parentId(parentFolderServerId)
            .isSubscribed(true)
            .build()
        val response = setMailbox(
            SetMailboxMethodCall.builder()
                .accountId(accountId)
                .create(mapOf(CREATION_ID to mailbox)),
        )

        response.notCreated?.get(CREATION_ID)?.let { throw it.toMessagingException("create") }
        return response.created?.get(CREATION_ID)?.id ?: throw MessagingException("Mailbox wasn't created", true)
    }

    fun renameFolder(folderServerId: String, newName: String) {
        validateName(newName)
        logger.debug(tag = TAG) { "Renaming mailbox $folderServerId" }

        val response = setMailbox(
            SetMailboxMethodCall.builder()
                .accountId(accountId)
                .update(mapOf(folderServerId to Patches.set("name", newName))),
        )

        response.notUpdated?.get(folderServerId)?.let { throw it.toMessagingException("rename") }
    }

    fun deleteFolder(folderServerId: String) {
        logger.debug(tag = TAG) { "Deleting mailbox $folderServerId" }

        val response = setMailbox(
            SetMailboxMethodCall.builder()
                .accountId(accountId)
                .destroy(arrayOf(folderServerId))
                .onDestroyRemoveEmails(false),
        )

        response.notDestroyed?.get(folderServerId)?.let { throw it.toMessagingException("delete") }
    }

    private fun setMailbox(builder: SetMailboxMethodCall.SetMailboxMethodCallBuilder): SetMailboxMethodResponse {
        val call = jmapClient.call(builder.build())
        return call.getMainResponseBlocking()
    }

    private fun validateName(name: String) {
        if (name.isBlank()) {
            throw MessagingException("Invalid folder name", true)
        }
    }

    private fun SetError.toMessagingException(operation: String): MessagingException {
        val details = description ?: type
        return MessagingException("Failed to $operation mailbox: $details", true)
    }
}
