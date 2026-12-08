package net.thunderbird.feature.push.internal

import android.content.Context
import androidx.work.ForegroundInfo
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.fsck.k9.backend.api.PushVerification
import com.fsck.k9.controller.push.PushController
import com.fsck.k9.notification.BackgroundWorkNotificationController
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.feature.account.AccountIdFactory

private const val TAG = "UnifiedPushWorker"

/**
 * Runs the network work of UnifiedPush: creating, verifying, renewing and removing subscriptions, and syncing after a
 * push message.
 */
// IMPORTANT: Update K9WorkerFactory when moving this class out of "net.thunderbird.feature.push".
class UnifiedPushWorker internal constructor(
    private val manager: UnifiedPushManager,
    private val pushFolderSync: PushFolderSync,
    private val notificationController: BackgroundWorkNotificationController,
    private val pushController: PushController,
    private val logger: Logger,
    context: Context,
    parameters: WorkerParameters,
) : Worker(context, parameters) {

    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    override fun doWork(): Result {
        // The process may have been started for this work; the direct connection must resume if UnifiedPush stops
        pushController.init()

        val action = inputData.getString(ARG_ACTION)
        if (action == ACTION_RENEW) {
            manager.renew()
            return Result.success()
        }

        val accountId = inputData.getString(ARG_ACCOUNT_ID)?.let { AccountIdFactory.of(it) } ?: return Result.failure()
        when (action) {
            ACTION_SUBSCRIBE -> manager.subscribe(accountId)

            ACTION_VERIFY -> {
                val verification = PushVerification(
                    pushSubscriptionId = inputData.getString(ARG_SUBSCRIPTION_ID) ?: return Result.failure(),
                    verificationCode = inputData.getString(ARG_VERIFICATION_CODE) ?: return Result.failure(),
                )
                manager.verify(accountId, verification)
            }

            ACTION_DESTROY -> {
                val subscriptionId = inputData.getString(ARG_SUBSCRIPTION_ID) ?: return Result.failure()
                try {
                    manager.destroy(accountId, subscriptionId)
                } catch (e: Exception) {
                    // The server stops using it when it expires
                    logger.warn(TAG, e) { "Failed to remove push subscription" }
                }
            }

            ACTION_SYNC -> pushFolderSync.sync(accountId)

            else -> return Result.failure()
        }
        return Result.success()
    }

    override fun getForegroundInfo(): ForegroundInfo {
        val notificationText = applicationContext.getString(R.string.push_background_work_notification)
        val notification = notificationController.createNotification(notificationText)
        return ForegroundInfo(notificationController.notificationId, notification)
    }

    internal companion object {
        const val ARG_ACTION = "action"
        const val ARG_ACCOUNT_ID = "accountUuid"
        const val ARG_SUBSCRIPTION_ID = "subscriptionId"
        const val ARG_VERIFICATION_CODE = "verificationCode"

        const val ACTION_SUBSCRIBE = "subscribe"
        const val ACTION_VERIFY = "verify"
        const val ACTION_DESTROY = "destroy"
        const val ACTION_SYNC = "sync"
        const val ACTION_RENEW = "renew"
    }
}
