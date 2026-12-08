package com.fsck.k9.ui.managefolders

import androidx.fragment.app.Fragment
import com.fsck.k9.ui.R
import com.fsck.k9.ui.managefolders.FolderManagementContract.Effect

internal fun Fragment.getFolderOperationFailedText(effect: Effect.OperationFailed): String {
    return if (effect.message.isNullOrBlank()) {
        getString(R.string.folder_operation_failed)
    } else {
        getString(R.string.folder_operation_failed_with_reason, effect.message)
    }
}
