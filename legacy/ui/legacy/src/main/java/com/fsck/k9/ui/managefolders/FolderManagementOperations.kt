package com.fsck.k9.ui.managefolders

import com.fsck.k9.controller.MessagingController
import net.thunderbird.feature.account.AccountId

/**
 * Creates, renames and deletes folders on the server.
 *
 * The functions are blocking and throw on failure.
 */
interface FolderManagementOperations {
    fun isFolderManagementSupported(accountId: AccountId): Boolean

    fun createFolder(accountId: AccountId, name: String, parentFolderId: Long?)

    fun renameFolder(accountId: AccountId, folderId: Long, newName: String)

    fun deleteFolder(accountId: AccountId, folderId: Long)
}

internal class MessagingControllerFolderManagementOperations(
    private val messagingController: MessagingController,
) : FolderManagementOperations {
    override fun isFolderManagementSupported(accountId: AccountId): Boolean {
        return messagingController.supportsFolderManagement(accountId)
    }

    override fun createFolder(accountId: AccountId, name: String, parentFolderId: Long?) {
        messagingController.createFolderSynchronous(accountId, name, parentFolderId)
    }

    override fun renameFolder(accountId: AccountId, folderId: Long, newName: String) {
        messagingController.renameFolderSynchronous(accountId, folderId, newName)
    }

    override fun deleteFolder(accountId: AccountId, folderId: Long) {
        messagingController.deleteFolderSynchronous(accountId, folderId)
    }
}
