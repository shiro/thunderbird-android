package com.fsck.k9.backend.imap

import com.fsck.k9.mail.store.imap.ImapStore
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.feature.mail.folder.api.FOLDER_DEFAULT_PATH_DELIMITER
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter

internal class CommandFolderManagement(private val imapStore: ImapStore) {

    fun createFolder(name: String, parentFolderServerId: String?) {
        val delimiter = getPathDelimiter()
        validateName(name, delimiter)

        val serverId = if (parentFolderServerId == null) name else "$parentFolderServerId$delimiter$name"
        val folder = imapStore.getFolder(serverId)
        try {
            if (!folder.create()) {
                throw MessagingException("Failed to create folder", true)
            }
        } finally {
            folder.close()
        }
    }

    fun renameFolder(folderServerId: String, newName: String) {
        val delimiter = getPathDelimiter()
        validateName(newName, delimiter)

        val parentPath = folderServerId.substringBeforeLast(delimiter, missingDelimiterValue = "")
        val newServerId = if (parentPath.isEmpty()) newName else "$parentPath$delimiter$newName"

        val folder = imapStore.getFolder(folderServerId)
        try {
            folder.rename(newServerId)
        } finally {
            folder.close()
        }
    }

    fun deleteFolder(folderServerId: String) {
        val folder = imapStore.getFolder(folderServerId)
        try {
            folder.delete()
        } finally {
            folder.close()
        }
    }

    private fun getPathDelimiter(): FolderPathDelimiter {
        return imapStore.getFolders().firstNotNullOfOrNull { it.folderPathDelimiter }
            ?: FOLDER_DEFAULT_PATH_DELIMITER
    }

    private fun validateName(name: String, delimiter: FolderPathDelimiter) {
        if (name.isBlank() || name.contains(delimiter)) {
            throw MessagingException("Invalid folder name", true)
        }
    }
}
