package net.thunderbird.feature.push.internal

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.fsck.k9.controller.push.PushController
import org.koin.core.component.KoinComponent
import org.koin.core.component.inject

/**
 * Falls back to the direct connection as soon as the chosen UnifiedPush distributor is uninstalled. Only enabled
 * while a distributor is chosen.
 */
internal class DistributorRemovedReceiver : BroadcastReceiver(), KoinComponent {
    private val manager: UnifiedPushManager by inject()
    private val pushController: PushController by inject()

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_PACKAGE_FULLY_REMOVED) return
        val packageName = intent.data?.schemeSpecificPart ?: return
        if (manager.onDistributorRemoved(packageName)) pushController.init()
    }
}
