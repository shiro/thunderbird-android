package net.thunderbird.feature.push

import androidx.activity.ComponentActivity

/**
 * Asks once whether to receive push through an installed UnifiedPush distributor.
 */
interface PushDistributorPrompt {
    /**
     * Shows the prompt if an account wants push, a distributor is installed, none has been chosen and the user hasn't
     * declined.
     */
    fun showIfNeeded(activity: ComponentActivity)
}
