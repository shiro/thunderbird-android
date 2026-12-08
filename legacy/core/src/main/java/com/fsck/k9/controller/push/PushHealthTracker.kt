package com.fsck.k9.controller.push

import java.util.concurrent.ConcurrentHashMap
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.push.PushTransportManager

/** A folder covered by push is checked again once its last check is this old, in case a push message got lost. */
internal const val PUSH_SAFETY_NET_INTERVAL_MILLIS = 6 * 60 * 60 * 1000L

/**
 * Remembers since when push has been delivering changes for each account, so that periodic checks can skip the folders
 * push keeps up to date. Direct connections report their health through [setDirectPushHealthy], UnifiedPush is read
 * from [pushTransportManager].
 */
@OptIn(ExperimentalTime::class)
class PushHealthTracker(
    private val pushTransportManager: PushTransportManager,
    private val clock: Clock,
) {
    private val directPushHealthySince = ConcurrentHashMap<AccountId, Long>()
    private val pushFolderChanges = mutableMapOf<AccountId, PushFolderSet>()

    private val nowMillis: Long
        get() = clock.now().toEpochMilliseconds()

    fun setDirectPushHealthy(accountId: AccountId, healthy: Boolean) {
        if (healthy) {
            directPushHealthySince.putIfAbsent(accountId, nowMillis)
        } else {
            directPushHealthySince.remove(accountId)
        }
    }

    /**
     * Returns since when push has covered [pushFolderServerIds] without interruption, or `null` if push isn't healthy.
     * Changing the push folders restarts that time, so folders that just became push folders get checked.
     */
    @Synchronized
    fun coveredSinceMillis(accountId: AccountId, pushFolderServerIds: Set<String>): Long? {
        val previous = pushFolderChanges[accountId]
        val changedAtMillis = if (previous?.serverIds == pushFolderServerIds) {
            previous.changedAtMillis
        } else {
            nowMillis
        }
        pushFolderChanges[accountId] = PushFolderSet(pushFolderServerIds, changedAtMillis)

        val healthySinceMillis =
            pushTransportManager.externalPushActiveSinceMillis(accountId) ?: directPushHealthySince[accountId]
        return healthySinceMillis?.let { maxOf(it, changedAtMillis) }
    }

    private class PushFolderSet(val serverIds: Set<String>, val changedAtMillis: Long)
}

/**
 * Whether push covers the folder, so that a periodic check can skip it. Push must have been healthy since before the
 * folder's last check, otherwise changes made while it was down aren't known.
 */
internal fun isCoveredByPush(
    isPushFolder: Boolean,
    lastCheckedMillis: Long,
    coveredSinceMillis: Long?,
    nowMillis: Long,
): Boolean {
    return isPushFolder &&
        coveredSinceMillis != null &&
        coveredSinceMillis <= lastCheckedMillis &&
        lastCheckedMillis <= nowMillis &&
        nowMillis - lastCheckedMillis < PUSH_SAFETY_NET_INTERVAL_MILLIS
}
