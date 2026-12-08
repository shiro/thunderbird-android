package net.thunderbird.feature.push.internal.ui

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.ui.platform.ComposeView
import kotlinx.collections.immutable.toImmutableList
import net.thunderbird.core.ui.theme.api.FeatureThemeProvider
import net.thunderbird.feature.push.PushDistributorPrompt
import net.thunderbird.feature.push.internal.UnifiedPushManager

private const val VIEW_TAG = "PushDistributorPrompt"

internal class DefaultPushDistributorPrompt(
    private val manager: UnifiedPushManager,
    private val themeProvider: FeatureThemeProvider,
) : PushDistributorPrompt {
    override fun showIfNeeded(activity: ComponentActivity) {
        val decorView = activity.window.decorView
        if (decorView.findViewWithTag<ComposeView>(VIEW_TAG) != null || !manager.shouldPrompt()) return

        val distributors = manager.getInstalledDistributors()
            .map { (packageName, name) -> Distributor(packageName, name) }
            .toImmutableList()

        val composeView = ComposeView(activity)
        val close = { (composeView.parent as? ViewGroup)?.removeView(composeView) }
        composeView.tag = VIEW_TAG
        composeView.setContent {
            themeProvider.WithTheme {
                DistributorPromptDialog(
                    distributors = distributors,
                    onUseClick = { distributor ->
                        close()
                        manager.useDistributor(distributor.packageName)
                    },
                    onDeclineClick = {
                        close()
                        manager.declinePrompt()
                    },
                    // Asks again next time
                    onDismiss = { close() },
                )
            }
        }
        activity.addContentView(
            composeView,
            ViewGroup.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT),
        )
    }
}
