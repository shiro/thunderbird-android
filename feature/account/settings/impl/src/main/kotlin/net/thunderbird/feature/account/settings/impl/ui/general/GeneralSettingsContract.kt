package net.thunderbird.feature.account.settings.impl.ui.general

import androidx.compose.runtime.Stable
import com.eygraber.uri.Uri
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.core.ui.contract.mvi.UnidirectionalViewModel
import net.thunderbird.core.ui.setting.SettingValue.Select.SelectOption
import net.thunderbird.core.ui.setting.Settings
import net.thunderbird.core.validation.input.IntegerInputField
import net.thunderbird.core.validation.input.StringInputField
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.avatar.Avatar
import net.thunderbird.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateAccountNameError
import net.thunderbird.feature.account.settings.impl.domain.AccountSettingsDomainContract.ValidateMonogramError

internal interface GeneralSettingsContract {

    interface ViewModel : UnidirectionalViewModel<State, Event, Effect>

    @Stable
    data class State(
        val subtitle: String? = null,
        val name: StringInputField = StringInputField(),
        val color: IntegerInputField = IntegerInputField(),
        val avatarType: AvatarType = AvatarType.MONOGRAM,
        val avatar: Avatar? = null,
        val avatarMonogram: StringInputField = StringInputField(),
        val protocol: SelectOption? = null,
        val protocolSwitch: ProtocolSwitchState = ProtocolSwitchState.Idle,
    )

    sealed interface ProtocolSwitchTarget {
        data class Jmap(val url: String) : ProtocolSwitchTarget
        data object Imap : ProtocolSwitchTarget
    }

    sealed interface ProtocolSwitchState {
        data object Idle : ProtocolSwitchState
        data class Checking(val toImap: Boolean) : ProtocolSwitchState
        data class NeedUrl(val url: String, val hasError: Boolean) : ProtocolSwitchState
        data class ConfirmDiscard(val target: ProtocolSwitchTarget) : ProtocolSwitchState
        data object ImapValidationFailed : ProtocolSwitchState
    }

    enum class AvatarType {
        MONOGRAM,
        IMAGE,
        ICON,
    }

    sealed interface Event {
        data class OnNameChange(val name: String) : Event
        data class OnColorChange(val color: Int) : Event
        data class OnAvatarChange(val avatar: Avatar) : Event
        data object OnSelectAvatarImageClick : Event
        data class OnAvatarImagePicked(val uri: Uri) : Event
        data object OnManageFoldersSelected : Event
        data object OnAccountIdClick : Event
        data class OnProtocolChange(val protocolId: String) : Event
        data class OnJmapUrlSubmit(val url: String) : Event
        data class OnProtocolSwitchConfirm(val target: ProtocolSwitchTarget) : Event
        data object OnProtocolSwitchDismiss : Event

        data object OnBackPressed : Event
    }

    sealed interface Effect {
        object NavigateBack : Effect
        object OpenAvatarImagePicker : Effect
        object OpenManageFolders : Effect
        data class CopyAccountId(val accountId: String) : Effect
        data class ProtocolSwitched(val target: ProtocolSwitchTarget) : Effect
    }

    interface Validator {
        fun validateName(name: String): Outcome<Unit, ValidateAccountNameError>
        fun validateMonogram(monogram: String): Outcome<Unit, ValidateMonogramError>
    }

    fun interface SettingsBuilder {
        fun build(
            accountId: AccountId,
            state: State,
            onEvent: (Event) -> Unit,
        ): Settings
    }
}
