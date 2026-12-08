package net.thunderbird.feature.push.internal.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import kotlinx.collections.immutable.ImmutableList
import net.thunderbird.components.ui.bolt.atom.RadioGroup
import net.thunderbird.components.ui.bolt.atom.button.ButtonText
import net.thunderbird.components.ui.bolt.organism.BasicDialog
import net.thunderbird.feature.push.internal.R

/**
 * Asks whether to receive push through a UnifiedPush distributor, with a choice if several are installed.
 */
@Composable
internal fun DistributorPromptDialog(
    distributors: ImmutableList<Distributor>,
    onUseClick: (Distributor) -> Unit,
    onDeclineClick: () -> Unit,
    onDismiss: () -> Unit,
) {
    var selected by remember { mutableStateOf(distributors.first()) }
    val hasChoice = distributors.size > 1

    BasicDialog(
        headlineText = stringResource(R.string.push_distributor_prompt_title),
        supportingText = if (hasChoice) {
            stringResource(R.string.push_distributor_prompt_text_choice)
        } else {
            stringResource(R.string.push_distributor_prompt_text, selected.name)
        },
        content = if (hasChoice) {
            {
                RadioGroup(
                    onClick = { selected = it },
                    options = distributors,
                    optionTitle = { it.name },
                    selectedOption = selected,
                )
            }
        } else {
            null
        },
        buttons = {
            ButtonText(
                text = stringResource(R.string.push_distributor_prompt_decline),
                onClick = onDeclineClick,
            )
            ButtonText(
                text = stringResource(R.string.push_distributor_prompt_use),
                onClick = { onUseClick(selected) },
            )
        },
        onDismissRequest = onDismiss,
    )
}
