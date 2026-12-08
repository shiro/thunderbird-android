package net.thunderbird.feature.push.internal

import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import net.thunderbird.feature.account.AccountId
import org.unifiedpush.android.connector.UnifiedPush

/**
 * Access to the UnifiedPush distributors (push apps such as ntfy) installed on the device.
 */
internal interface UnifiedPushDistributors {
    /** Package names of the installed distributors. */
    fun getInstalled(): List<String>

    /** The distributor saved in the connector; `null` once it was uninstalled. */
    fun getSaved(): String?

    /** The distributor the user chose, if it is still installed. */
    fun getChosen(): String? = getSaved()?.takeIf { it in getInstalled() }

    /** Saves the choice and starts watching for the distributor's removal. */
    fun choose(packageName: String)

    /** Stops watching for the removal of the chosen distributor. */
    fun stopWatchingRemoval()
    fun getName(packageName: String): String

    /** Asks the chosen distributor for an endpoint for this account; it's delivered to [UnifiedPushService]. */
    fun register(accountId: AccountId)
    fun unregister(accountId: AccountId)
}

internal class AndroidUnifiedPushDistributors(private val context: Context) : UnifiedPushDistributors {
    override fun getInstalled(): List<String> {
        return UnifiedPush.getDistributors(context).filter { it != context.packageName }
    }

    override fun getSaved(): String? = UnifiedPush.getSavedDistributor(context)

    override fun choose(packageName: String) {
        UnifiedPush.saveDistributor(context, packageName)
        setRemovalReceiverEnabled(true)
    }

    override fun stopWatchingRemoval() {
        setRemovalReceiverEnabled(false)
    }

    private fun setRemovalReceiverEnabled(enabled: Boolean) {
        val state = if (enabled) {
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
        } else {
            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
        }
        val componentName = ComponentName(context, DistributorRemovedReceiver::class.java)
        context.packageManager.setComponentEnabledSetting(componentName, state, PackageManager.DONT_KILL_APP)
    }

    override fun getName(packageName: String): String {
        val packageManager = context.packageManager
        return try {
            packageManager.getApplicationLabel(packageManager.getApplicationInfo(packageName, 0)).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            packageName
        }
    }

    override fun register(accountId: AccountId) {
        UnifiedPush.register(context, accountId.toString())
    }

    override fun unregister(accountId: AccountId) {
        UnifiedPush.unregister(context, accountId.toString())
    }
}
