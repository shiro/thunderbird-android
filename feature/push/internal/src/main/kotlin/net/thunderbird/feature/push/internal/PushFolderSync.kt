package net.thunderbird.feature.push.internal

import android.content.ContentResolver
import com.fsck.k9.backend.BackendManager
import com.fsck.k9.controller.MessagingController
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.fold
import net.thunderbird.core.preference.BackgroundOps
import net.thunderbird.core.preference.GeneralSettingsManager
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.mail.folder.api.data.repository.PushFoldersQueryRepository

private const val TAG = "PushFolderSync"

/**
 * Syncs the push folders that changed, like the direct connection (`BackendPusher`) does after a change notification.
 */
internal class PushFolderSync(
    private val backendManager: BackendManager,
    private val messagingController: MessagingController,
    private val pushFoldersQueryRepository: PushFoldersQueryRepository,
    private val generalSettingsManager: GeneralSettingsManager,
    private val logger: Logger,
) {
    @Suppress("TooGenericExceptionCaught")
    fun sync(accountId: AccountId) {
        if (isBackgroundSyncDisabled()) {
            logger.debug(TAG) { "Background sync is disabled. Skipping push sync." }
            return
        }

        val changes = try {
            backendManager.getBackend(accountId).detectChangedFolders()
        } catch (e: Exception) {
            logger.warn(TAG, e) { "Couldn't determine changed folders, syncing all push folders" }
            null
        }

        if (changes?.folderListChanged == true) {
            messagingController.refreshFolderListSynchronous(accountId)
        }

        val pushFolders = runBlocking { pushFoldersQueryRepository.getAllByAccountId(accountId) }.fold(
            onSuccess = { folders -> folders.map { it.serverId } },
            onFailure = { error ->
                logger.error(TAG) { "Failed to get push folders: $error" }
                emptyList()
            },
        )
        val folders = pushFolders.filter { changes == null || it in changes.folderServerIds }
        logger.debug(TAG) { "Syncing ${folders.size} push folders" }
        folders.forEach { messagingController.synchronizeMailboxBlocking(accountId, it) }
    }

    private fun isBackgroundSyncDisabled(): Boolean {
        return when (generalSettingsManager.getConfig().network.backgroundOps) {
            BackgroundOps.NEVER -> true
            BackgroundOps.ALWAYS -> false
            BackgroundOps.WHEN_CHECKED_AUTO_SYNC -> !ContentResolver.getMasterSyncAutomatically()
        }
    }
}
