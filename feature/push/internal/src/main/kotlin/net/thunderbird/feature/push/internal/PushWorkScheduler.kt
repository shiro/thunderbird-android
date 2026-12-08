package net.thunderbird.feature.push.internal

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.fsck.k9.backend.api.PushVerification
import java.util.concurrent.TimeUnit
import net.thunderbird.feature.account.AccountId

/**
 * Runs push work in WorkManager, so it also happens when the push message woke up a dead process.
 */
internal interface PushWorkScheduler {
    fun enqueueSubscribe(accountId: AccountId)
    fun enqueueVerify(accountId: AccountId, verification: PushVerification)
    fun enqueueDestroy(accountId: AccountId, subscriptionId: String)

    /** Checks the account for changes and syncs the changed push folders. */
    fun enqueueSync(accountId: AccountId)

    fun setRenewalEnabled(enabled: Boolean)

    /**
     * Renews before the expiry. Not constrained to a network, so a failed renewal falls back to the direct connection
     * in time.
     */
    fun scheduleRenewal(accountId: AccountId, delayMillis: Long)
    fun cancelRenewal(accountId: AccountId)
}

private const val RENEWAL_WORK_NAME = "UnifiedPushRenewal"

internal class WorkManagerPushWorkScheduler(private val context: Context) : PushWorkScheduler {
    private val workManager: WorkManager
        get() = WorkManager.getInstance(context)

    override fun enqueueSubscribe(accountId: AccountId) {
        enqueueSubscriptionWork(accountId, UnifiedPushWorker.ACTION_SUBSCRIBE)
    }

    override fun enqueueVerify(accountId: AccountId, verification: PushVerification) {
        enqueueSubscriptionWork(accountId, UnifiedPushWorker.ACTION_VERIFY) {
            putString(UnifiedPushWorker.ARG_SUBSCRIPTION_ID, verification.pushSubscriptionId)
            putString(UnifiedPushWorker.ARG_VERIFICATION_CODE, verification.verificationCode)
        }
    }

    override fun enqueueDestroy(accountId: AccountId, subscriptionId: String) {
        enqueueSubscriptionWork(accountId, UnifiedPushWorker.ACTION_DESTROY) {
            putString(UnifiedPushWorker.ARG_SUBSCRIPTION_ID, subscriptionId)
        }
    }

    /**
     * Subscription work of an account runs in order, so a verification that arrives while the subscription is still
     * being created is handled after it.
     */
    private fun enqueueSubscriptionWork(accountId: AccountId, action: String, extras: Data.Builder.() -> Unit = {}) {
        val request = createRequest(accountId, action, extras)
        val workName = "UnifiedPushSubscription-$accountId"
        workManager.enqueueUniqueWork(workName, ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    /** A push message arriving during a sync appends another sync, so its changes aren't missed. */
    override fun enqueueSync(accountId: AccountId) {
        val request = createRequest(accountId, UnifiedPushWorker.ACTION_SYNC)
        workManager.enqueueUniqueWork("UnifiedPushSync-$accountId", ExistingWorkPolicy.APPEND_OR_REPLACE, request)
    }

    override fun setRenewalEnabled(enabled: Boolean) {
        if (enabled) {
            val request = PeriodicWorkRequest.Builder(UnifiedPushWorker::class.java, 1, TimeUnit.DAYS)
                .setConstraints(networkConstraints)
                .setInputData(workDataOf(UnifiedPushWorker.ARG_ACTION to UnifiedPushWorker.ACTION_RENEW))
                .build()
            workManager.enqueueUniquePeriodicWork(RENEWAL_WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request)
        } else {
            workManager.cancelUniqueWork(RENEWAL_WORK_NAME)
        }
    }

    override fun scheduleRenewal(accountId: AccountId, delayMillis: Long) {
        val request = OneTimeWorkRequest.Builder(UnifiedPushWorker::class.java)
            .setInitialDelay(delayMillis.coerceAtLeast(0), TimeUnit.MILLISECONDS)
            .setInputData(workDataOf(UnifiedPushWorker.ARG_ACTION to UnifiedPushWorker.ACTION_RENEW))
            .build()
        workManager.enqueueUniqueWork("UnifiedPushRenewal-$accountId", ExistingWorkPolicy.REPLACE, request)
    }

    override fun cancelRenewal(accountId: AccountId) {
        workManager.cancelUniqueWork("UnifiedPushRenewal-$accountId")
    }

    private fun createRequest(
        accountId: AccountId,
        action: String,
        extras: Data.Builder.() -> Unit = {},
    ): OneTimeWorkRequest {
        val data = Data.Builder()
            .putString(UnifiedPushWorker.ARG_ACTION, action)
            .putString(UnifiedPushWorker.ARG_ACCOUNT_ID, accountId.toString())
            .apply(extras)
            .build()

        return OneTimeWorkRequest.Builder(UnifiedPushWorker::class.java)
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setConstraints(networkConstraints)
            .setInputData(data)
            .build()
    }

    private val networkConstraints = Constraints.Builder()
        .setRequiredNetworkType(NetworkType.CONNECTED)
        .build()
}
