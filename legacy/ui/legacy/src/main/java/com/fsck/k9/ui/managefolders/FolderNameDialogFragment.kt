package com.fsck.k9.ui.managefolders

import android.app.Dialog
import android.os.Bundle
import androidx.appcompat.app.AlertDialog
import androidx.core.os.bundleOf
import androidx.core.widget.doAfterTextChanged
import androidx.fragment.app.DialogFragment
import androidx.fragment.app.setFragmentResult
import com.fsck.k9.ui.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.fsck.k9.ui.base.R as BaseR

/**
 * Asks for a folder name. The entered name is delivered as fragment result with the key passed to [newInstance].
 */
class FolderNameDialogFragment : DialogFragment() {
    override fun onCreateDialog(savedInstanceState: Bundle?): Dialog {
        val arguments = requireArguments()
        val requestKey = arguments.getString(ARG_REQUEST_KEY) ?: error("Missing argument '$ARG_REQUEST_KEY'")

        val view = layoutInflater.inflate(R.layout.dialog_folder_name, null)
        val nameInput = view.findViewById<TextInputEditText>(R.id.folder_name)
        if (savedInstanceState == null) {
            nameInput.setText(arguments.getString(ARG_INITIAL_NAME).orEmpty())
            nameInput.setSelection(nameInput.text?.length ?: 0)
        }

        val dialog = MaterialAlertDialogBuilder(requireContext())
            .setTitle(arguments.getString(ARG_TITLE))
            .setView(view)
            .setPositiveButton(arguments.getString(ARG_POSITIVE_BUTTON)) { _, _ ->
                setFragmentResult(requestKey, bundleOf(RESULT_NAME to nameInput.text.toString().trim()))
            }
            .setNegativeButton(BaseR.string.cancel_action, null)
            .create()

        dialog.setOnShowListener {
            val positiveButton = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positiveButton.isEnabled = !nameInput.text.isNullOrBlank()
            nameInput.doAfterTextChanged { positiveButton.isEnabled = !it.isNullOrBlank() }
        }

        return dialog
    }

    companion object {
        const val RESULT_NAME = "name"

        private const val ARG_REQUEST_KEY = "requestKey"
        private const val ARG_TITLE = "title"
        private const val ARG_POSITIVE_BUTTON = "positiveButton"
        private const val ARG_INITIAL_NAME = "initialName"

        fun newInstance(
            requestKey: String,
            title: String,
            positiveButton: String,
            initialName: String? = null,
        ): FolderNameDialogFragment {
            return FolderNameDialogFragment().apply {
                arguments = bundleOf(
                    ARG_REQUEST_KEY to requestKey,
                    ARG_TITLE to title,
                    ARG_POSITIVE_BUTTON to positiveButton,
                    ARG_INITIAL_NAME to initialName,
                )
            }
        }
    }
}
