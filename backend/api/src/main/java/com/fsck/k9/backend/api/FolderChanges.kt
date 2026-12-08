package com.fsck.k9.backend.api

/**
 * Result of [Backend.detectChangedFolders].
 *
 * @param folderServerIds Server IDs of the folders that should be synced. Folders not included don't need to be
 *   synced. A backend should keep reporting a folder until it has been synced successfully, so a failed sync is
 *   retried after the next check.
 * @param folderListChanged `true` if folders were created, deleted or changed and the folder list should be refreshed
 *   before syncing.
 */
data class FolderChanges(
    val folderServerIds: Set<String>,
    val folderListChanged: Boolean,
)
