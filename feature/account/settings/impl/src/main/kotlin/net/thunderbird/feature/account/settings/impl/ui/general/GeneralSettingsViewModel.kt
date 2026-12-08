package net.thunderbird.feature.account.settings.impl.ui.general

import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.components.core.outcome.handle
import net.thunderbird.core.android.account.AccountProtocolSwitcher
import net.thunderbird.core.common.mail.Protocols
import net.thunderbird.core.ui.contract.mvi.BaseViewModel
import net.thunderbird.core.ui.setting.SettingValue.Select.SelectOption
import net.thunderbird.core.validation.input.IntegerInputField
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.settings.impl.domain.AccountSettingsDomainContract.AccountSettingError
import net.thunderbird.feature.account.settings.impl.domain.AccountSettingsDomainContract.UpdateGeneralSettingCommand
import net.thunderbird.feature.account.settings.impl.domain.AccountSettingsDomainContract.UseCase
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.Effect
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.ProtocolSwitchState
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.ProtocolSwitchTarget
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.State

private const val TAG = "GeneralSettingsViewModel"

@Suppress("TooManyFunctions")
internal class GeneralSettingsViewModel(
    private val accountId: AccountId,
    private val getAccountName: UseCase.GetAccountName,
    private val getAccountProfile: UseCase.GetAccountProfile,
    private val updateGeneralSettings: UseCase.UpdateGeneralSettings,
    private val updateAvatarImage: UseCase.UpdateAvatarImage,
    private val getLegacyAccount: UseCase.GetLegacyAccount,
    private val protocolSwitcher: AccountProtocolSwitcher,
    private val logger: Logger,
    initialState: State = State(),
) : BaseViewModel<State, Event, Effect>(initialState), GeneralSettingsContract.ViewModel {

    init {
        observeAccountName()
        observeGeneralSettings()
        loadProtocol()
    }

    private var switchJob: Job? = null
    private var incomingHost: String = ""

    override fun event(event: Event) {
        when (event) {
            is Event.OnBackPressed -> emitEffect(Effect.NavigateBack)

            is Event.OnAvatarChange -> updateSetting(UpdateGeneralSettingCommand.UpdateAvatar(event.avatar))

            is Event.OnColorChange -> updateSetting(UpdateGeneralSettingCommand.UpdateColor(event.color))

            is Event.OnNameChange -> updateSetting(UpdateGeneralSettingCommand.UpdateName(event.name))

            is Event.OnSelectAvatarImageClick -> emitEffect(Effect.OpenAvatarImagePicker)

            is Event.OnAvatarImagePicked -> onAvatarImagePicked(event)

            is Event.OnManageFoldersSelected -> emitEffect(Effect.OpenManageFolders)

            is Event.OnAccountIdClick -> emitEffect(Effect.CopyAccountId(accountId.toString()))

            is Event.OnProtocolChange -> onProtocolChange(event.protocolId)

            is Event.OnJmapUrlSubmit -> validateJmapUrl(event.url)

            is Event.OnProtocolSwitchConfirm -> performSwitch(event.target)

            is Event.OnProtocolSwitchDismiss -> {
                switchJob?.cancel()
                updateState { it.copy(protocolSwitch = ProtocolSwitchState.Idle) }
            }
        }
    }

    private fun loadProtocol() {
        viewModelScope.launch {
            getLegacyAccount(accountId).handle(
                onSuccess = { account ->
                    val type = account.incomingServerSettings.type
                    incomingHost = account.incomingServerSettings.host
                    updateState { it.copy(protocol = protocolOption(type)) }
                },
                onFailure = { handleError(it) },
            )
        }
    }

    private fun protocolOption(type: String): SelectOption = SelectOption(id = type, title = { type.uppercase() })

    private fun onProtocolChange(protocolId: String) {
        when (protocolId) {
            state.value.protocol?.id -> Unit
            Protocols.JMAP -> startJmapDetection()
            Protocols.IMAP -> startImapSwitch()
            else -> Unit
        }
    }

    private fun startJmapDetection() {
        switchJob?.cancel()
        updateState { it.copy(protocolSwitch = ProtocolSwitchState.Checking(toImap = false)) }
        switchJob = viewModelScope.launch {
            val endpoint = protocolSwitcher.detectEndpoint(accountId)
            if (endpoint != null) {
                continueSwitch(ProtocolSwitchTarget.Jmap(endpoint))
            } else {
                updateState {
                    it.copy(
                        protocolSwitch = ProtocolSwitchState.NeedUrl(url = "https://$incomingHost", hasError = false),
                    )
                }
            }
        }
    }

    private fun validateJmapUrl(url: String) {
        switchJob?.cancel()
        updateState { it.copy(protocolSwitch = ProtocolSwitchState.Checking(toImap = false)) }
        switchJob = viewModelScope.launch {
            if (protocolSwitcher.validateEndpoint(accountId, url)) {
                continueSwitch(ProtocolSwitchTarget.Jmap(url.trim()))
            } else {
                updateState { it.copy(protocolSwitch = ProtocolSwitchState.NeedUrl(url = url, hasError = true)) }
            }
        }
    }

    private fun startImapSwitch() {
        switchJob?.cancel()
        updateState { it.copy(protocolSwitch = ProtocolSwitchState.Checking(toImap = true)) }
        switchJob = viewModelScope.launch {
            if (protocolSwitcher.validateImapSettings(accountId)) {
                continueSwitch(ProtocolSwitchTarget.Imap)
            } else {
                updateState { it.copy(protocolSwitch = ProtocolSwitchState.ImapValidationFailed) }
            }
        }
    }

    private suspend fun continueSwitch(target: ProtocolSwitchTarget) {
        if (protocolSwitcher.hasPendingChanges(accountId)) {
            updateState { it.copy(protocolSwitch = ProtocolSwitchState.ConfirmDiscard(target)) }
        } else {
            performSwitch(target)
        }
    }

    private fun performSwitch(target: ProtocolSwitchTarget) {
        val toImap = target is ProtocolSwitchTarget.Imap
        updateState { it.copy(protocolSwitch = ProtocolSwitchState.Checking(toImap = toImap)) }
        switchJob = viewModelScope.launch {
            when (target) {
                is ProtocolSwitchTarget.Jmap -> protocolSwitcher.switchToJmap(accountId, target.url)
                is ProtocolSwitchTarget.Imap -> protocolSwitcher.switchToImap(accountId)
            }
            val newType = if (toImap) Protocols.IMAP else Protocols.JMAP
            updateState {
                it.copy(protocol = protocolOption(newType), protocolSwitch = ProtocolSwitchState.Idle)
            }
            emitEffect(Effect.ProtocolSwitched(target))
        }
    }

    private fun onAvatarImagePicked(event: Event.OnAvatarImagePicked) {
        viewModelScope.launch {
            updateAvatarImage(accountId, event.uri).handle(
                onSuccess = { avatarImage ->
                    updateSetting(UpdateGeneralSettingCommand.UpdateAvatar(avatarImage))
                },
                onFailure = { handleError(it) },
            )
        }
    }

    private fun observeAccountName() {
        getAccountName(accountId)
            .onEach { outcome ->
                outcome.handle(
                    onSuccess = { updateState { state -> state.copy(subtitle = it) } },
                    onFailure = { handleError(it) },
                )
            }.launchIn(viewModelScope)
    }

    private fun observeGeneralSettings() {
        getAccountProfile(accountId)
            .onEach { outcome ->
                outcome.handle(
                    onSuccess = { profile ->
                        updateState { state ->
                            state.copy(
                                name = state.name.updateValue(profile.name),
                                color = IntegerInputField(value = profile.color),
                                avatar = profile.avatar,
                            )
                        }
                    },
                    onFailure = { handleError(it) },
                )
            }.launchIn(viewModelScope)
    }

    private fun updateSetting(command: UpdateGeneralSettingCommand) {
        viewModelScope.launch {
            updateGeneralSettings(accountId, command)
        }
    }

    private fun handleError(error: AccountSettingError) {
        when (error) {
            is AccountSettingError.NotFound -> logger.error(tag = TAG, message = { error.message })
            is AccountSettingError.StorageError -> logger.error(tag = TAG, message = { error.message })
            is AccountSettingError.UnsupportedFormat -> logger.error(tag = TAG, message = { error.message })
            is AccountSettingError.UnsupportedMessageFormat -> logger.error(tag = TAG, message = { error.message })
            is AccountSettingError.UnsupportedQuoteStyle -> logger.error(tag = TAG, message = { error.message })
        }
    }
}
