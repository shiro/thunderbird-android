package com.fsck.k9.backend.jmap

import com.fsck.k9.backend.api.BackendFolder
import com.fsck.k9.backend.api.BackendStorage

/**
 * Remembers which folders changed on the server and haven't been synced successfully since.
 *
 * Each marking uses a new value, so a sync only clears the mark it saw when it started. A change detected while a
 * sync is running is kept for the next sync.
 */
internal class FolderChangeTracker(private val backendStorage: BackendStorage) {
    private val lock = Any()
    private var lastMark = System.currentTimeMillis()

    fun markChanged(folderServerIds: Collection<String>) = synchronized(lock) {
        if (folderServerIds.isEmpty()) return
        val mark = ++lastMark
        for (folderServerId in folderServerIds) {
            backendStorage.getFolder(folderServerId).setFolderExtraNumber(EXTRA_CHANGE_MARK, mark)
        }
    }

    /**
     * Returns the local folders that changed since their last successful sync, including folders never synced.
     */
    fun getChangedFolders(): Set<String> = synchronized(lock) {
        backendStorage.getFolderServerIds().filterTo(mutableSetOf()) { folderServerId ->
            val backendFolder = backendStorage.getFolder(folderServerId)
            backendFolder.readChangeMark() != NO_MARK || !CommandSync.hasQueryState(backendFolder)
        }
    }

    fun getChangeMark(backendFolder: BackendFolder): Long = synchronized(lock) {
        backendFolder.readChangeMark()
    }

    fun clearChangeMark(backendFolder: BackendFolder, mark: Long) = synchronized(lock) {
        if (mark != NO_MARK && backendFolder.readChangeMark() == mark) {
            backendFolder.setFolderExtraNumber(EXTRA_CHANGE_MARK, NO_MARK)
        }
    }

    private fun BackendFolder.readChangeMark(): Long = getFolderExtraNumber(EXTRA_CHANGE_MARK) ?: NO_MARK

    private companion object {
        const val EXTRA_CHANGE_MARK = "jmapChangeMark"
        const val NO_MARK = 0L
    }
}
