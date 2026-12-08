package com.fsck.k9.ui.managefolders

import android.os.Bundle
import android.view.Menu
import android.view.MenuInflater
import android.view.MenuItem
import android.view.View
import android.widget.Toast
import androidx.core.view.MenuHost
import androidx.core.view.MenuProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.fragment.findNavController
import androidx.preference.Preference
import app.k9mail.legacy.ui.folder.FolderNameFormatter
import com.fsck.k9.fragment.ConfirmationDialogFragment
import com.fsck.k9.fragment.ConfirmationDialogFragment.ConfirmationDialogFragmentListener
import com.fsck.k9.ui.R
import com.fsck.k9.ui.base.livedata.observeNotNull
import com.fsck.k9.ui.managefolders.FolderManagementContract.Effect
import com.fsck.k9.ui.managefolders.FolderManagementContract.Event
import com.takisoft.preferencex.PreferenceFragmentCompat
import kotlinx.coroutines.launch
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.AccountIdFactory
import net.thunderbird.feature.mail.folder.FolderType
import net.thunderbird.feature.mail.folder.api.Folder
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import org.koin.core.parameter.parametersOf
import com.fsck.k9.ui.base.R as BaseR

class FolderSettingsFragment : PreferenceFragmentCompat(), ConfirmationDialogFragmentListener {
    private val viewModel: FolderSettingsViewModel by viewModel()
    private val folderNameFormatter: FolderNameFormatter by inject()
    private val folderManagementViewModel: FolderManagementViewModel by viewModel { parametersOf(accountId) }

    private lateinit var accountId: AccountId
    private var folder: Folder? = null

    override fun onCreatePreferencesFix(savedInstanceState: Bundle?, rootKey: String?) {
        // Set empty preferences resource while data is being loaded
        setPreferencesFromResource(R.xml.empty_preferences, null)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val menuHost: MenuHost = requireActivity()
        menuHost.addMenuProvider(
            object : MenuProvider {
                override fun onCreateMenu(menu: Menu, menuInflater: MenuInflater) {
                    menuInflater.inflate(R.menu.folder_settings_option, menu)

                    val clearFolderItem = menu.findItem(R.id.clear_local_folder)
                    clearFolderItem.isVisible = viewModel.showClearFolderInMenu

                    val showFolderManagement = isFolderManagementAvailable()
                    menu.findItem(R.id.create_subfolder).isVisible = showFolderManagement
                    menu.findItem(R.id.rename_folder).isVisible = showFolderManagement
                    menu.findItem(R.id.delete_folder).isVisible = showFolderManagement
                }

                override fun onMenuItemSelected(menuItem: MenuItem): Boolean {
                    return when (menuItem.itemId) {
                        R.id.clear_local_folder -> {
                            viewModel.showClearFolderConfirmationDialog()
                            true
                        }
                        R.id.create_subfolder -> {
                            showFolderNameDialog(REQUEST_CREATE_SUBFOLDER)
                            true
                        }
                        R.id.rename_folder -> {
                            showFolderNameDialog(REQUEST_RENAME_FOLDER)
                            true
                        }
                        R.id.delete_folder -> {
                            showDeleteFolderConfirmationDialog()
                            true
                        }
                        else -> false
                    }
                }
            },
            viewLifecycleOwner,
            Lifecycle.State.RESUMED,
        )

        val arguments = arguments ?: error("Arguments missing")
        val accountIdRaw = arguments.getString(EXTRA_ACCOUNT) ?: error("Missing argument '$EXTRA_ACCOUNT'")
        accountId = AccountIdFactory.of(accountIdRaw)
        val folderId = arguments.getLong(EXTRA_FOLDER_ID)

        viewModel.getFolderSettingsLiveData(accountId, folderId)
            .observeNotNull(viewLifecycleOwner) { folderSettingsResult ->
                when (folderSettingsResult) {
                    is FolderNotFound -> navigateBack()
                    is FolderSettingsData -> initPreferences(folderSettingsResult)
                }
            }

        viewModel.getActionEvents().observeNotNull(this) { handleActionEvents(it) }

        initializeFolderManagement(folderId)
    }

    private fun initializeFolderManagement(folderId: Long) {
        childFragmentManager.setFragmentResultListener(REQUEST_CREATE_SUBFOLDER, viewLifecycleOwner) { _, result ->
            val name = result.getString(FolderNameDialogFragment.RESULT_NAME).orEmpty()
            folderManagementViewModel.event(Event.CreateFolder(name, parentFolderId = folderId))
        }
        childFragmentManager.setFragmentResultListener(REQUEST_RENAME_FOLDER, viewLifecycleOwner) { _, result ->
            val name = result.getString(FolderNameDialogFragment.RESULT_NAME).orEmpty()
            folderManagementViewModel.event(Event.RenameFolder(folderId, name))
        }

        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                folderManagementViewModel.effect.collect { effect ->
                    handleFolderManagementEffect(effect)
                }
            }
        }
    }

    private fun isFolderManagementAvailable(): Boolean {
        val folder = folder ?: return false
        return !folder.isLocalOnly &&
            folder.type == FolderType.REGULAR &&
            folderManagementViewModel.state.value.isFolderManagementSupported
    }

    private fun showFolderNameDialog(requestKey: String) {
        val isRename = requestKey == REQUEST_RENAME_FOLDER
        val dialog = if (isRename) {
            FolderNameDialogFragment.newInstance(
                requestKey = requestKey,
                title = getString(R.string.dialog_rename_folder_title),
                positiveButton = getString(R.string.dialog_rename_folder_action),
                initialName = folder?.name,
            )
        } else {
            FolderNameDialogFragment.newInstance(
                requestKey = requestKey,
                title = getString(R.string.dialog_create_folder_title),
                positiveButton = getString(R.string.dialog_create_folder_action),
            )
        }
        dialog.show(childFragmentManager, TAG_FOLDER_NAME_DIALOG)
    }

    private fun showDeleteFolderConfirmationDialog() {
        val folder = folder ?: return
        val dialogFragment = ConfirmationDialogFragment.newInstance(
            DIALOG_DELETE_FOLDER,
            getString(R.string.dialog_confirm_delete_folder_title),
            getString(R.string.dialog_confirm_delete_folder_message, folderNameFormatter.displayName(folder)),
            getString(R.string.dialog_confirm_delete_folder_action),
            getString(BaseR.string.cancel_action),
        )
        dialogFragment.setTargetFragment(this, REQUEST_DELETE_FOLDER)
        dialogFragment.show(requireFragmentManager(), TAG_DELETE_FOLDER_CONFIRMATION)
    }

    private fun handleFolderManagementEffect(effect: Effect) {
        val text = when (effect) {
            is Effect.OperationSucceeded -> when (effect.operation) {
                FolderOperation.CREATE -> getString(R.string.folder_created)
                FolderOperation.RENAME -> getString(R.string.folder_renamed)
                FolderOperation.DELETE -> getString(R.string.folder_deleted)
            }
            is Effect.OperationFailed -> getFolderOperationFailedText(effect)
        }
        Toast.makeText(requireContext(), text, Toast.LENGTH_LONG).show()

        // A renamed folder can get a new server ID (IMAP) and a deleted folder is gone, so leave this screen.
        if (effect is Effect.OperationSucceeded && effect.operation != FolderOperation.CREATE) {
            navigateBack()
        }
    }

    private fun navigateBack() {
        findNavController().popBackStack()
    }

    private fun initPreferences(folderSettings: FolderSettingsData) {
        folder = folderSettings.folder
        preferenceManager.preferenceDataStore = folderSettings.dataStore
        setPreferencesFromResource(R.xml.folder_settings_preferences, null)

        setCategoryTitle(folderSettings)
        updateMenu()
        setPreferenceVisibility(folderSettings)
    }

    private fun updateMenu() {
        requireActivity().invalidateOptionsMenu()
    }

    private fun setCategoryTitle(folderSettings: FolderSettingsData) {
        val folderDisplayName = folderNameFormatter.displayName(folderSettings.folder)
        findPreference<Preference>(PREFERENCE_TOP_CATEGORY)!!.title = folderDisplayName
    }

    private fun handleActionEvents(action: Action) {
        when (action) {
            is Action.ShowClearFolderConfirmationDialog -> showClearFolderConfirmationDialog()
        }
    }

    private fun showClearFolderConfirmationDialog() {
        val dialogFragment = ConfirmationDialogFragment.newInstance(
            DIALOG_CLEAR_FOLDER,
            getString(R.string.dialog_confirm_clear_local_folder_title),
            getString(R.string.dialog_confirm_clear_local_folder_message),
            getString(R.string.dialog_confirm_clear_local_folder_action),
            getString(BaseR.string.cancel_action),
        )
        dialogFragment.setTargetFragment(this, REQUEST_CLEAR_FOLDER)
        dialogFragment.show(requireFragmentManager(), TAG_CLEAR_FOLDER_CONFIRMATION)
    }

    private fun setPreferenceVisibility(folderSettings: FolderSettingsData) {
        if (folderSettings.folder.isLocalOnly) {
            requirePreference<Preference>(PREFERENCE_SYNC).isVisible = false
            requirePreference<Preference>(PREFERENCE_PUSH).isVisible = false
            requirePreference<Preference>(PREFERENCE_NOTIFICATIONS).isVisible = false
        }
    }

    override fun doPositiveClick(dialogId: Int) {
        when (dialogId) {
            DIALOG_CLEAR_FOLDER -> {
                viewModel.onClearFolderConfirmation()
            }
            DIALOG_DELETE_FOLDER -> {
                folder?.let { folderManagementViewModel.event(Event.DeleteFolder(it.id)) }
            }
        }
    }

    override fun doNegativeClick(dialogId: Int) = Unit

    override fun dialogCancelled(dialogId: Int) = Unit

    private fun <T : Preference> requirePreference(key: String): T {
        return findPreference(key) ?: error("Preference '$key' not found")
    }

    companion object {
        const val EXTRA_ACCOUNT = "account"
        const val EXTRA_FOLDER_ID = "folderId"

        private const val DIALOG_CLEAR_FOLDER = 1
        private const val REQUEST_CLEAR_FOLDER = 1
        private const val TAG_CLEAR_FOLDER_CONFIRMATION = "clear_folder_confirmation"
        private const val DIALOG_DELETE_FOLDER = 2
        private const val REQUEST_DELETE_FOLDER = 2
        private const val TAG_DELETE_FOLDER_CONFIRMATION = "delete_folder_confirmation"
        private const val TAG_FOLDER_NAME_DIALOG = "folder_name_dialog"
        private const val REQUEST_CREATE_SUBFOLDER = "createSubfolder"
        private const val REQUEST_RENAME_FOLDER = "renameFolder"

        private const val PREFERENCE_TOP_CATEGORY = "folder_settings"
        private const val PREFERENCE_SYNC = "folder_settings_sync"
        private const val PREFERENCE_PUSH = "folder_settings_push"
        private const val PREFERENCE_NOTIFICATIONS = "folder_settings_notifications"
    }
}
