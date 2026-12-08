package com.fsck.k9.ui.managefolders

import net.thunderbird.core.ui.contract.mvi.UnidirectionalViewModel

internal interface FolderManagementContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    data class State(
        val isFolderManagementSupported: Boolean = false,
    )

    sealed interface Event {
        data class CreateFolder(val name: String, val parentFolderId: Long? = null) : Event
        data class RenameFolder(val folderId: Long, val newName: String) : Event
        data class DeleteFolder(val folderId: Long) : Event
    }

    sealed interface Effect {
        val operation: FolderOperation

        data class OperationSucceeded(override val operation: FolderOperation) : Effect
        data class OperationFailed(override val operation: FolderOperation, val message: String?) : Effect
    }
}

enum class FolderOperation {
    CREATE,
    RENAME,
    DELETE,
}
