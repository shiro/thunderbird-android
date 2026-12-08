package com.fsck.k9.ui.managefolders

import androidx.lifecycle.viewModelScope
import com.fsck.k9.ui.managefolders.FolderManagementContract.Effect
import com.fsck.k9.ui.managefolders.FolderManagementContract.Event
import com.fsck.k9.ui.managefolders.FolderManagementContract.State
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.ui.contract.mvi.BaseViewModel
import net.thunderbird.feature.account.AccountId

private const val TAG = "FolderManagementViewModel"

internal class FolderManagementViewModel(
    private val accountId: AccountId,
    private val folderManagementOperations: FolderManagementOperations,
    private val logger: Logger,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BaseViewModel<State, Event, Effect>(
    initialState = State(
        isFolderManagementSupported = folderManagementOperations.isFolderManagementSupported(accountId),
    ),
),
    FolderManagementContract.ViewModel {

    override fun event(event: Event) {
        when (event) {
            is Event.CreateFolder -> execute(FolderOperation.CREATE) {
                folderManagementOperations.createFolder(accountId, event.name.trim(), event.parentFolderId)
            }

            is Event.RenameFolder -> execute(FolderOperation.RENAME) {
                folderManagementOperations.renameFolder(accountId, event.folderId, event.newName.trim())
            }

            is Event.DeleteFolder -> execute(FolderOperation.DELETE) {
                folderManagementOperations.deleteFolder(accountId, event.folderId)
            }
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun execute(operation: FolderOperation, block: () -> Unit) {
        viewModelScope.launch {
            val effect = try {
                withContext(ioDispatcher) { block() }
                Effect.OperationSucceeded(operation)
            } catch (e: Exception) {
                logger.error(tag = TAG, throwable = e) { "Folder operation $operation failed" }
                Effect.OperationFailed(operation, e.message)
            }
            emitEffect(effect)
        }
    }
}
