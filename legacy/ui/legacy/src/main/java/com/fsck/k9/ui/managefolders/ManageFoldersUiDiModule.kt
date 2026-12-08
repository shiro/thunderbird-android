package com.fsck.k9.ui.managefolders

import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module

internal val manageFoldersUiDiModule = module {
    factory<FolderManagementOperations> { MessagingControllerFolderManagementOperations(messagingController = get()) }
    viewModel { parameters ->
        FolderManagementViewModel(accountId = parameters.get(), folderManagementOperations = get(), logger = get())
    }
    viewModel { ManageFoldersViewModel(folderRepository = get()) }
    viewModel {
        FolderSettingsViewModel(
            accountManager = get(),
            folderDetailsRepository = get(),
            messagingController = get(),
        )
    }
}
