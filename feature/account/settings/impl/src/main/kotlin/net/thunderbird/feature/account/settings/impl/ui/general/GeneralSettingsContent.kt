package net.thunderbird.feature.account.settings.impl.ui.general

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import net.thunderbird.components.ui.bolt.atom.CircularProgressIndicator
import net.thunderbird.components.ui.bolt.atom.text.TextBodyMedium
import net.thunderbird.components.ui.bolt.atom.textfield.TextFieldOutlined
import net.thunderbird.components.ui.bolt.organism.AlertDialog
import net.thunderbird.core.ui.setting.Setting
import net.thunderbird.core.ui.setting.SettingValue
import net.thunderbird.core.ui.setting.SettingValue.SegmentedButton.SegmentedButtonOption
import net.thunderbird.core.ui.setting.SettingViewProvider
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.avatar.Avatar
import net.thunderbird.feature.account.settings.R
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.ProtocolSwitchState
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.SettingsBuilder
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.State

@Composable
internal fun GeneralSettingsContent(
    accountId: AccountId,
    state: State,
    onEvent: (Event) -> Unit,
    provider: SettingViewProvider,
    builder: SettingsBuilder,
    modifier: Modifier = Modifier,
) {
    val settings = remember(state, builder, onEvent) {
        builder.build(
            accountId = accountId,
            state = state,
            onEvent = onEvent,
        )
    }

    ProtocolSwitchDialogs(state = state.protocolSwitch, onEvent = onEvent)

    provider.SettingView(
        title = stringResource(R.string.account_settings_general_title),
        subtitle = state.subtitle,
        settings = settings,
        onSettingValueChange = { setting -> handleSettingChange(accountId, setting, onEvent) },
        onBack = { onEvent(Event.OnBackPressed) },
        modifier = modifier,
    )
}

private fun handleSettingChange(
    accountId: AccountId,
    setting: Setting,
    onEvent: (Event) -> Unit,
) {
    when (setting) {
        is SettingValue.Text -> handleTextChange(accountId, setting, onEvent)

        is SettingValue.Color -> handleColorChange(setting, onEvent)

        is SettingValue.SegmentedButton<*> -> handleSegmentedChange(setting, onEvent)

        is SettingValue.IconList -> handleIconListChange(accountId, setting, onEvent)

        is SettingValue.Select -> {
            if (setting.id == GeneralSettingId.PROTOCOL) onEvent(Event.OnProtocolChange(setting.value.id))
        }

        else -> Unit
    }
}

private fun handleTextChange(accountId: AccountId, setting: SettingValue.Text, onEvent: (Event) -> Unit) {
    when (setting.id) {
        GeneralSettingId.NAME -> onEvent(Event.OnNameChange(setting.value))
        GeneralSettingId.AVATAR_MONOGRAM -> onEvent(Event.OnAvatarChange(Avatar.Monogram(accountId, setting.value)))
        else -> Unit
    }
}

private fun handleColorChange(setting: SettingValue.Color, onEvent: (Event) -> Unit) {
    if (setting.id == GeneralSettingId.COLOR) {
        onEvent(Event.OnColorChange(setting.value))
    }
}

private fun handleSegmentedChange(setting: SettingValue.SegmentedButton<*>, onEvent: (Event) -> Unit) {
    when (setting.id) {
        GeneralSettingId.AVATAR_OPTIONS -> {
            @Suppress("UNCHECKED_CAST")
            val avatarOption = setting.value as SegmentedButtonOption<Avatar>
            onEvent(Event.OnAvatarChange(avatarOption.value))
        }

        GeneralSettingId.AVATAR_ICON -> {
            @Suppress("UNCHECKED_CAST")
            val iconOption = setting.value as SegmentedButtonOption<Avatar>
            onEvent(Event.OnAvatarChange(iconOption.value))
        }

        else -> Unit
    }
}

private fun handleIconListChange(
    accountId: AccountId,
    setting: SettingValue.IconList,
    onEvent: (Event) -> Unit,
) {
    when (setting.id) {
        GeneralSettingId.AVATAR_ICON -> {
            val iconOption = setting.icons.firstOrNull { it == setting.value }
            if (iconOption != null) {
                onEvent(
                    Event.OnAvatarChange(
                        Avatar.Icon(
                            accountId = accountId,
                            name = iconOption.id,
                        ),
                    ),
                )
            }
        }

        else -> Unit
    }
}

@Suppress("LongMethod")
@Composable
private fun ProtocolSwitchDialogs(
    state: ProtocolSwitchState,
    onEvent: (Event) -> Unit,
) {
    when (state) {
        is ProtocolSwitchState.Idle -> Unit

        is ProtocolSwitchState.Checking -> AlertDialog(
            title = stringResource(R.string.account_settings_general_protocol_title),
            confirmText = stringResource(R.string.account_settings_cancel_action),
            onConfirmClick = { onEvent(Event.OnProtocolSwitchDismiss) },
            onDismissRequest = {},
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                Spacer(modifier = Modifier.width(16.dp))
                TextBodyMedium(
                    text = stringResource(
                        if (state.toImap) {
                            R.string.account_settings_switch_to_imap_checking
                        } else {
                            R.string.account_settings_switch_to_jmap_checking
                        },
                    ),
                )
            }
        }

        is ProtocolSwitchState.NeedUrl -> {
            var url by remember(state.url) { mutableStateOf(state.url) }
            AlertDialog(
                title = stringResource(R.string.account_settings_switch_to_jmap_url_title),
                confirmText = stringResource(R.string.account_settings_okay_action),
                onConfirmClick = { onEvent(Event.OnJmapUrlSubmit(url)) },
                dismissText = stringResource(R.string.account_settings_cancel_action),
                onDismissClick = { onEvent(Event.OnProtocolSwitchDismiss) },
                onDismissRequest = { onEvent(Event.OnProtocolSwitchDismiss) },
                confirmButtonEnabled = url.isNotBlank(),
            ) {
                Column {
                    TextBodyMedium(text = stringResource(R.string.account_settings_switch_to_jmap_url_message))
                    Spacer(modifier = Modifier.height(8.dp))
                    TextFieldOutlined(
                        value = url,
                        onValueChange = { url = it },
                        label = stringResource(R.string.account_settings_switch_to_jmap_url_label),
                        hasError = state.hasError,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                    )
                    if (state.hasError) {
                        TextBodyMedium(text = stringResource(R.string.account_settings_switch_to_jmap_url_error))
                    }
                }
            }
        }

        is ProtocolSwitchState.ConfirmDiscard -> AlertDialog(
            title = stringResource(R.string.account_settings_switch_to_jmap_warning_title),
            text = stringResource(R.string.account_settings_switch_to_jmap_warning_message),
            confirmText = stringResource(R.string.account_settings_switch_to_jmap_confirm),
            onConfirmClick = { onEvent(Event.OnProtocolSwitchConfirm(state.target)) },
            dismissText = stringResource(R.string.account_settings_cancel_action),
            onDismissClick = { onEvent(Event.OnProtocolSwitchDismiss) },
            onDismissRequest = { onEvent(Event.OnProtocolSwitchDismiss) },
        )

        is ProtocolSwitchState.ImapValidationFailed -> AlertDialog(
            title = stringResource(R.string.account_settings_switch_to_imap_error_title),
            text = stringResource(R.string.account_settings_switch_to_imap_error_message),
            confirmText = stringResource(R.string.account_settings_okay_action),
            onConfirmClick = { onEvent(Event.OnProtocolSwitchDismiss) },
            onDismissRequest = { onEvent(Event.OnProtocolSwitchDismiss) },
        )
    }
}
