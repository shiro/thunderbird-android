package com.fsck.k9.backends

import app.k9mail.legacy.mailstore.MessageStoreManager
import com.fsck.k9.backend.BackendManager
import com.fsck.k9.controller.MessagingController
import com.fsck.k9.mailstore.LocalStoreProvider
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.mail.folder.api.OutboxFolderManager
import net.thunderbird.feature.push.PushTransportManager

class MessagingProtocolSwitchLocalData(
    private val localStoreProvider: LocalStoreProvider,
    private val messageStoreManager: MessageStoreManager,
    private val outboxFolderManager: OutboxFolderManager,
    private val backendManager: BackendManager,
    private val messagingController: MessagingController,
    private val pushTransportManager: PushTransportManager,
) : ProtocolSwitchLocalData {

    override suspend fun hasPendingChanges(accountId: AccountId): Boolean = withContext(Dispatchers.IO) {
        outboxFolderManager.hasPendingMessages(accountId) ||
            localStoreProvider.getInstance(accountId).pendingCommands.isNotEmpty()
    }

    override suspend fun clear(accountId: AccountId) = withContext(Dispatchers.IO) {
        localStoreProvider.getInstance(accountId).removePendingCommands()
        val messageStore = messageStoreManager.getMessageStore(accountId)
        val serverIds = messageStore.getFolders(excludeLocalOnly = true) { it.serverId }.filterNotNull()
        messageStore.deleteFolders(serverIds)
        // Needs the backend of the old protocol
        pushTransportManager.removeAccount(accountId)
        backendManager.removeBackend(accountId)
    }

    override fun startSync(accountId: AccountId) {
        thread(name = "protocol-switch-sync") {
            backendManager.removeBackend(accountId)
            messagingController.refreshFolderListSynchronous(accountId)
            messagingController.checkMail(
                accountId = accountId,
                ignoreLastCheckedTime = true,
                useManualWakeLock = false,
                notify = false,
                listener = null,
            )
        }
    }
}
