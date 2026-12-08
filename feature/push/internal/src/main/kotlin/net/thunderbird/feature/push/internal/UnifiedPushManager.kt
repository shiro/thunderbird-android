package net.thunderbird.feature.push.internal

import com.fsck.k9.backend.api.PushVerification
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.push.PushTransportManager
import net.thunderbird.feature.push.PushTransportStatus

private const val TAG = "UnifiedPushManager"
private const val MINUTE_MILLIS = 60_000L
private const val HOUR_MILLIS = 60 * MINUTE_MILLIS

/** Without a verification within this time a registration counts as failed and is retried on the next renewal. */
internal const val VERIFICATION_TIMEOUT_MILLIS = 2 * MINUTE_MILLIS
internal const val SUBSCRIPTION_LIFETIME_MILLIS = 7 * 24 * HOUR_MILLIS
internal const val RENEWAL_THRESHOLD_MILLIS = 48 * HOUR_MILLIS

/** How long before the expiry a subscription is renewed; the server may have shortened its lifetime. */
internal fun renewalMarginMillis(lifetimeMillis: Long) = minOf(RENEWAL_THRESHOLD_MILLIS, lifetimeMillis / 2)

private fun SubscriptionState.needsRenewal(nowMillis: Long): Boolean {
    return expiresAtMillis != null && expiresAtMillis - nowMillis <= renewalMarginMillis(expiresAtMillis - sinceMillis)
}

/**
 * Push arrives through UnifiedPush only while the subscription is verified and not expired. Until then the account
 * keeps its direct connection, so nothing is missed while a subscription is set up or after it failed.
 */
internal fun SubscriptionState?.isActive(nowMillis: Long): Boolean {
    return this != null &&
        status == SubscriptionStatus.ACTIVE &&
        (expiresAtMillis == null || expiresAtMillis > nowMillis)
}

private fun SubscriptionState?.needsRegistration(nowMillis: Long): Boolean {
    return when (this?.status) {
        null, SubscriptionStatus.FAILED -> true

        SubscriptionStatus.REGISTERING, SubscriptionStatus.VERIFYING -> {
            nowMillis - sinceMillis > VERIFICATION_TIMEOUT_MILLIS
        }

        SubscriptionStatus.ACTIVE -> !isActive(nowMillis)
    }
}

/**
 * Manages a UnifiedPush registration and server push subscription per account (RFC 8620 §7.2):
 * endpoint from the distributor → subscription created → server posts a verification → subscription verified (active)
 * → renewed before it expires.
 */
@OptIn(ExperimentalTime::class)
@Suppress("TooManyFunctions")
internal class UnifiedPushManager(
    private val store: UnifiedPushStore,
    private val distributors: UnifiedPushDistributors,
    private val client: PushSubscriptionClient,
    private val workScheduler: PushWorkScheduler,
    private val clock: Clock,
    private val logger: Logger,
) : PushTransportManager {
    private val lock = Any()
    private val changeEvents = MutableSharedFlow<Unit>(
        replay = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
    )

    override val changes: Flow<Unit> = changeEvents

    private val now: Long
        get() = clock.now().toEpochMilliseconds()

    override fun isExternalPushActive(accountId: AccountId): Boolean {
        return isActive(accountId) && distributors.getChosen() != null
    }

    override fun externalPushActiveSinceMillis(accountId: AccountId): Long? {
        return if (isExternalPushActive(accountId)) store.getState(accountId)?.sinceMillis else null
    }

    private fun isActive(accountId: AccountId): Boolean {
        return store.getState(accountId).isActive(now) && !store.isTemporarilyUnavailable(accountId)
    }

    override fun setPushAccounts(accountIds: Set<AccountId>) {
        synchronized(lock) {
            val previous = store.pushAccounts
            val added = accountIds - previous
            val removed = previous - accountIds
            if (added.isEmpty() && removed.isEmpty()) return

            logger.debug(TAG) { "Push accounts changed: ${added.size} added, ${removed.size} removed" }
            store.pushAccounts = accountIds
            // Turning push on for an account asks again whether to use a distributor
            if (added.isNotEmpty()) store.isPromptDeclined = false
            removed.forEach { unsubscribe(it, unregister = true) }
            if (distributors.getChosen() != null) {
                added.filter { store.getState(it) == null }.forEach { register(it) }
            }
            workScheduler.setRenewalEnabled(accountIds.isNotEmpty())
        }
        notifyChanged()
    }

    @Suppress("TooGenericExceptionCaught")
    override fun removeAccount(accountId: AccountId) {
        val subscriptionId = synchronized(lock) {
            val subscriptionId = store.getState(accountId)?.subscriptionId
            if (accountId in store.pushAccounts) {
                store.pushAccounts -= accountId
                distributors.unregister(accountId)
            }
            store.removeAccount(accountId)
            workScheduler.cancelRenewal(accountId)
            subscriptionId
        }
        notifyChanged()

        if (subscriptionId != null) {
            try {
                client.destroy(accountId, subscriptionId)
            } catch (e: Exception) {
                logger.warn(TAG, e) { "Failed to remove push subscription" }
            }
        }
    }

    override fun observeStatus(accountId: AccountId): Flow<PushTransportStatus?> {
        return changes
            .onStart { emit(Unit) }
            .map { getStatus(accountId) }
            .distinctUntilChanged()
    }

    private fun getStatus(accountId: AccountId): PushTransportStatus? {
        if (accountId !in store.pushAccounts) return null
        val chosen = distributors.getChosen()
        return when {
            chosen != null && isActive(accountId) -> {
                PushTransportStatus.UnifiedPush(distributors.getName(chosen))
            }

            distributors.getInstalled().isEmpty() -> PushTransportStatus.DirectConnectionNoDistributor

            else -> PushTransportStatus.DirectConnection
        }
    }

    fun shouldPrompt(): Boolean {
        return store.pushAccounts.isNotEmpty() &&
            !store.isPromptDeclined &&
            distributors.getChosen() == null &&
            distributors.getInstalled().isNotEmpty()
    }

    fun getInstalledDistributors(): List<Pair<String, String>> {
        return distributors.getInstalled().map { it to distributors.getName(it) }
    }

    fun useDistributor(packageName: String) {
        synchronized(lock) {
            logger.debug(TAG) { "Distributor chosen" }
            distributors.choose(packageName)
            store.chosenDistributor = packageName
            store.pushAccounts.forEach { register(it) }
        }
    }

    fun declinePrompt() {
        store.isPromptDeclined = true
    }

    fun onNewEndpoint(accountId: AccountId, endpoint: PushEndpoint) {
        setTemporarilyUnavailable(accountId, false)
        synchronized(lock) {
            if (accountId !in store.pushAccounts) {
                distributors.unregister(accountId)
                return
            }
            val state = store.getState(accountId)
            if (state.isActive(now) && store.getEndpoint(accountId) == endpoint) return

            logger.debug(TAG) { "New endpoint, creating push subscription" }
            store.setEndpoint(accountId, endpoint)
            store.setState(accountId, SubscriptionState(SubscriptionStatus.REGISTERING, now))
            workScheduler.enqueueSubscribe(accountId)
        }
        notifyChanged()
    }

    /**
     * Anything but a verification, including messages that couldn't be decrypted or parsed, is a wake-up signal to
     * check for new mail.
     */
    @Suppress("TooGenericExceptionCaught")
    fun onMessage(accountId: AccountId, content: ByteArray, decrypted: Boolean) {
        if (accountId !in store.pushAccounts) return
        setTemporarilyUnavailable(accountId, false)

        val verification = if (decrypted) {
            try {
                client.parseVerification(accountId, content.decodeToString())
            } catch (e: Exception) {
                logger.warn(TAG, e) { "Failed to parse push message" }
                null
            }
        } else {
            null
        }

        if (verification != null) {
            workScheduler.enqueueVerify(accountId, verification)
        } else {
            workScheduler.enqueueSync(accountId)
        }
    }

    fun onRegistrationFailed(accountId: AccountId) {
        logger.debug(TAG) { "Registration failed" }
        setFailed(accountId)
    }

    /** The distributor can't deliver messages for now; the direct connection takes over until it can again. */
    fun onTempUnavailable(accountId: AccountId) {
        logger.debug(TAG) { "Distributor temporarily unavailable" }
        setTemporarilyUnavailable(accountId, true)
    }

    /** Returns `true` if [packageName] was the chosen distributor and its accounts need the direct connection. */
    fun onDistributorRemoved(packageName: String): Boolean {
        synchronized(lock) {
            if (packageName != store.chosenDistributor || distributors.getChosen() != null) return false
            logger.debug(TAG) { "Distributor removed" }
            store.chosenDistributor = null
            distributors.stopWatchingRemoval()
            store.pushAccounts.filter { store.getState(it) != null }.forEach { unsubscribe(it, unregister = false) }
        }
        notifyChanged()
        return true
    }

    private fun setTemporarilyUnavailable(accountId: AccountId, unavailable: Boolean) {
        if (store.isTemporarilyUnavailable(accountId) == unavailable) return
        store.setTemporarilyUnavailable(accountId, unavailable)
        notifyChanged()
    }

    fun onUnregistered(accountId: AccountId) {
        logger.debug(TAG) { "Unregistered by distributor" }
        synchronized(lock) { unsubscribe(accountId, unregister = false) }
        notifyChanged()
    }

    @Suppress("TooGenericExceptionCaught", "ReturnCount")
    fun subscribe(accountId: AccountId) {
        val endpoint = synchronized(lock) {
            if (accountId !in store.pushAccounts) return
            store.getEndpoint(accountId) ?: return
        }

        try {
            val subscriptionId = client.create(accountId, store.getDeviceClientId(accountId), endpoint)
            synchronized(lock) {
                if (store.getEndpoint(accountId) != endpoint) return
                val state = SubscriptionState(SubscriptionStatus.VERIFYING, now, subscriptionId = subscriptionId)
                store.setState(accountId, state)
            }
        } catch (e: Exception) {
            logger.warn(TAG, e) { "Failed to create push subscription" }
            setFailed(accountId)
        }
    }

    @Suppress("TooGenericExceptionCaught")
    fun verify(accountId: AccountId, verification: PushVerification) {
        val state = store.getState(accountId)
        if (state?.status != SubscriptionStatus.VERIFYING ||
            state.subscriptionId != verification.pushSubscriptionId
        ) {
            logger.debug(TAG) { "Ignoring verification of an unknown subscription" }
            return
        }

        try {
            val expiresAtMillis = client.verify(accountId, verification, now + SUBSCRIPTION_LIFETIME_MILLIS)
            synchronized(lock) {
                if (store.getState(accountId) != state) return
                val activeState = state.copy(
                    status = SubscriptionStatus.ACTIVE,
                    sinceMillis = now,
                    expiresAtMillis = expiresAtMillis,
                )
                store.setState(accountId, activeState)
                scheduleRenewal(accountId, activeState)
            }
            logger.debug(TAG) { "Push subscription verified" }
            notifyChanged()
            // Catch up on changes while switching over from the direct connection
            workScheduler.enqueueSync(accountId)
        } catch (e: Exception) {
            logger.warn(TAG, e) { "Failed to verify push subscription" }
            setFailed(accountId)
        }
    }

    /**
     * Renews subscriptions that expire soon, retries failed registrations and falls back to the direct connection when
     * the distributor is gone.
     */
    @Suppress("TooGenericExceptionCaught")
    fun renew() {
        val chosen = distributors.getChosen()
        for (accountId in store.pushAccounts) {
            val state = store.getState(accountId)
            when {
                chosen == null -> synchronized(lock) {
                    store.chosenDistributor = null
                    distributors.stopWatchingRemoval()
                    if (state != null) unsubscribe(accountId, unregister = false)
                }

                state.needsRegistration(now) -> synchronized(lock) { register(accountId) }

                state?.subscriptionId != null && state.needsRenewal(now) -> {
                    try {
                        val expiresAtMillis =
                            client.renew(accountId, state.subscriptionId, now + SUBSCRIPTION_LIFETIME_MILLIS)
                        synchronized(lock) {
                            if (store.getState(accountId) == state) {
                                val renewedState = state.copy(sinceMillis = now, expiresAtMillis = expiresAtMillis)
                                store.setState(accountId, renewedState)
                                scheduleRenewal(accountId, renewedState)
                            }
                        }
                    } catch (e: Exception) {
                        logger.warn(TAG, e) { "Failed to renew push subscription" }
                        synchronized(lock) { register(accountId) }
                    }
                }

                // In case the one-off renewal ran early or was lost
                state?.status == SubscriptionStatus.ACTIVE -> scheduleRenewal(accountId, state)
            }
        }
        notifyChanged()
    }

    private fun scheduleRenewal(accountId: AccountId, state: SubscriptionState) {
        val expiresAtMillis = state.expiresAtMillis ?: return
        val renewAtMillis = expiresAtMillis - renewalMarginMillis(expiresAtMillis - state.sinceMillis)
        workScheduler.scheduleRenewal(accountId, renewAtMillis - now)
    }

    private fun register(accountId: AccountId) {
        store.setState(accountId, SubscriptionState(SubscriptionStatus.REGISTERING, now))
        distributors.register(accountId)
    }

    private fun unsubscribe(accountId: AccountId, unregister: Boolean) {
        val subscriptionId = store.getState(accountId)?.subscriptionId
        if (unregister) distributors.unregister(accountId)
        store.setState(accountId, null)
        store.setEndpoint(accountId, null)
        workScheduler.cancelRenewal(accountId)
        if (subscriptionId != null) workScheduler.enqueueDestroy(accountId, subscriptionId)
    }

    private fun setFailed(accountId: AccountId) {
        synchronized(lock) {
            if (store.getState(accountId) == null) return
            store.setState(accountId, SubscriptionState(SubscriptionStatus.FAILED, now))
        }
        notifyChanged()
    }

    private fun notifyChanged() {
        changeEvents.tryEmit(Unit)
    }

    fun destroy(accountId: AccountId, subscriptionId: String) {
        client.destroy(accountId, subscriptionId)
    }
}
