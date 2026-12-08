package com.fsck.k9.controller.push

import com.fsck.k9.backend.BackendManager
import com.fsck.k9.helper.mapToSet
import com.fsck.k9.notification.PushNotificationManager
import com.fsck.k9.notification.PushNotificationState
import com.fsck.k9.notification.PushNotificationState.ALARM_PERMISSION_MISSING
import com.fsck.k9.notification.PushNotificationState.LISTENING
import com.fsck.k9.notification.PushNotificationState.WAIT_BACKGROUND_SYNC
import com.fsck.k9.notification.PushNotificationState.WAIT_NETWORK
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.GlobalScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import net.thunderbird.core.android.network.ConnectivityChangeListener
import net.thunderbird.core.android.network.ConnectivityManager
import net.thunderbird.components.core.outcome.fold
import net.thunderbird.core.android.account.LegacyAccount
import net.thunderbird.core.android.account.LegacyAccountManager
import net.thunderbird.core.preference.BackgroundOps
import net.thunderbird.core.preference.BackgroundSync
import net.thunderbird.core.preference.GeneralSettingsManager
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.AccountIdFactory
import net.thunderbird.feature.mail.folder.api.data.repository.PushFolderTrackingRepository
import net.thunderbird.feature.push.PushTransportManager
import net.thunderbird.legacy.logging.Log

private const val TAG = "PushController"

/**
 * Starts and stops [AccountPushController]s as necessary. Manages the Push foreground service.
 *
 * Accounts whose push arrives through [PushTransportManager] (UnifiedPush) need neither.
 */
@Suppress("LongParameterList")
class PushController internal constructor(
    private val accountManager: LegacyAccountManager,
    private val generalSettingsManager: GeneralSettingsManager,
    private val backendManager: BackendManager,
    private val pushServiceManager: PushServiceManager,
    private val bootCompleteManager: BootCompleteManager,
    private val autoSyncManager: AutoSyncManager,
    private val alarmPermissionManager: AlarmPermissionManager,
    private val pushNotificationManager: PushNotificationManager,
    private val connectivityManager: ConnectivityManager,
    private val accountPushControllerFactory: AccountPushControllerFactory,
    private val pushFolderTrackingRepository: PushFolderTrackingRepository,
    private val pushTransportManager: PushTransportManager,
    private val coroutineScope: CoroutineScope = GlobalScope,
    private val coroutineDispatcher: CoroutineDispatcher = Executors.newSingleThreadExecutor().asCoroutineDispatcher(),
) {
    private val lock = Any()
    private var initializationStarted = false

    @Volatile
    private var isServiceWanted = false
    private val pushers = mutableMapOf<String, AccountPushController>()

    private val pushEnabledCollectorJobs = mutableMapOf<AccountId, Job>()

    private val autoSyncListener = AutoSyncListener(::onAutoSyncChanged)
    private val connectivityChangeListener = object : ConnectivityChangeListener {
        override fun onConnectivityChanged() = this@PushController.onConnectivityChanged()
        override fun onConnectivityLost() = this@PushController.onConnectivityLost()
    }
    private val alarmPermissionListener = AlarmPermissionListener(::onAlarmPermissionGranted)

    /**
     * Initialize [PushController].
     *
     * Only call this method in situations where starting a foreground service is allowed.
     * See https://developer.android.com/about/versions/12/foreground-services
     */
    fun init() {
        synchronized(lock) {
            if (initializationStarted) {
                // An earlier init() from the background (e.g. a worker) may not have been allowed to start the service
                if (isServiceWanted && !pushServiceManager.isStarted) launchUpdatePushers()
                return
            }
            initializationStarted = true
        }

        coroutineScope.launch(coroutineDispatcher) {
            initInBackground()
        }
    }

    fun disablePush() {
        Log.v(TAG, "PushController.disablePush()")

        coroutineScope.launch(coroutineDispatcher) {
            for (account in accountManager.findAll()) {
                pushFolderTrackingRepository.disable(account.id)
            }
        }
    }

    private fun initInBackground() {
        Log.v(TAG, "PushController.initInBackground()")

        coroutineScope.launch {
            accountManager.observeAll()
                .distinctUntilChanged()
                .collect { _ ->
                    updatePushers()
                }
        }

        listenForBackgroundSyncChanges()
        backendManager.addListener(::onBackendChanged)
        pushTransportManager.changes
            .onEach { launchUpdatePushers() }
            .launchIn(coroutineScope)

        coroutineScope.launch {
            updatePushers()
        }
    }

    private fun listenForBackgroundSyncChanges() {
        generalSettingsManager.getConfigFlow()
            .map { it.network.backgroundOps }
            .distinctUntilChanged()
            .onEach {
                launchUpdatePushers()
            }
            .launchIn(coroutineScope)
    }

    private fun onAccountsChanged() {
        launchUpdatePushers()
    }

    private fun onAutoSyncChanged() {
        launchUpdatePushers()
    }

    private fun onAlarmPermissionGranted() {
        launchUpdatePushers()
    }

    private fun onConnectivityChanged() {
        coroutineScope.launch(coroutineDispatcher) {
            synchronized(lock) {
                for (accountPushController in pushers.values) {
                    accountPushController.reconnect()
                }
            }

            updatePushers()
        }
    }

    private fun onConnectivityLost() {
        launchUpdatePushers()
    }

    private fun onBackendChanged(accountId: AccountId) {
        coroutineScope.launch(coroutineDispatcher) {
            val accountPushController = synchronized(lock) {
                pushers.remove(accountId.toString())
            }

            accountPushController?.stop()
            updatePushers()
        }
    }

    private fun launchUpdatePushers() {
        coroutineScope.launch(coroutineDispatcher) {
            updatePushers()
        }
    }

    @Suppress("LongMethod", "CyclomaticComplexMethod")
    private suspend fun updatePushers() {
        Log.v(TAG, "PushController.updatePushers()")

        val generalSettings = generalSettingsManager.getSettings()

        val backgroundSyncDisabledViaSystem = autoSyncManager.isAutoSyncDisabled
        val backgroundSyncDisabledInApp =
            generalSettings.network.backgroundOps.toBackgroundSync() == BackgroundSync.NEVER
        val networkNotAvailable = !connectivityManager.isNetworkAvailable()
        val pushEnabledStates = getPushCapableAccounts().associateWith { account ->
            pushFolderTrackingRepository.isEnabled(account.id).fold(onSuccess = { it }, onFailure = { null })
        }
        val allPushAccounts = pushEnabledStates.filterValues { it == true }.keys
        // A failed lookup isn't a reason to remove push subscriptions
        if (null !in pushEnabledStates.values) {
            pushTransportManager.setPushAccounts(
                allPushAccounts
                    .filter { account -> backendManager.getBackend(account.id).supportsPushSubscriptions }
                    .mapToSet { it.id },
            )
        }
        val realPushAccounts = allPushAccounts.filterNotTo(mutableSetOf()) { account ->
            pushTransportManager.isExternalPushActive(account.id)
        }
        val alarmPermittedPushAccounts = realPushAccounts.filterByExactAlarmPermission(
            canScheduleExactAlarms = alarmPermissionManager.canScheduleExactAlarms(),
            requiresExactAlarms = { account -> backendManager.getBackend(account.id).pushRequiresExactAlarms },
        )
        val alarmPermissionMissing = alarmPermittedPushAccounts.size < realPushAccounts.size

        val shouldDisablePushAccounts = backgroundSyncDisabledViaSystem ||
            backgroundSyncDisabledInApp ||
            networkNotAvailable

        val pushAccounts = if (shouldDisablePushAccounts) {
            emptyList()
        } else {
            alarmPermittedPushAccounts
        }
        val pushAccountUuids = pushAccounts.map { it.id.toString() }

        val arePushersActive = synchronized(lock) {
            val currentPushAccountUuids = pushers.keys
            val startPushAccountUuids = pushAccountUuids - currentPushAccountUuids
            val stopPushAccountUuids = currentPushAccountUuids - pushAccountUuids

            if (stopPushAccountUuids.isNotEmpty()) {
                Log.v(TAG, "..Stopping PushController for accounts: %s", stopPushAccountUuids)
                for (accountUuid in stopPushAccountUuids) {
                    val accountPushController = pushers.remove(accountUuid)
                    accountPushController?.stop()
                }
            }

            if (startPushAccountUuids.isNotEmpty()) {
                Log.v(TAG, "..Starting PushController for accounts: %s", startPushAccountUuids)
                for (accountUuid in startPushAccountUuids) {
                    val accountId = AccountIdFactory.of(accountUuid)
                    pushers[accountUuid] =
                        accountPushControllerFactory.create(accountId).also { accountPushController ->
                            accountPushController.start()
                        }
                }
            }

            Log.v(TAG, "..Running PushControllers: %s", pushers.keys)

            pushers.isNotEmpty()
        }

        updatePushEnabledListeners(getPushCapableAccounts())

        when {
            realPushAccounts.isEmpty() -> {
                // Accounts on UnifiedPush keep the boot receiver, so push restarts after a reboot in case they need
                // the direct connection again
                stopServices(keepBootReceiver = allPushAccounts.isNotEmpty())
            }

            backgroundSyncDisabledViaSystem -> {
                setPushNotificationState(WAIT_BACKGROUND_SYNC)
                startServices(alarmPermissionMissing)
            }

            networkNotAvailable -> {
                setPushNotificationState(WAIT_NETWORK)
                startServices(alarmPermissionMissing)
            }

            alarmPermissionMissing -> {
                setPushNotificationState(ALARM_PERMISSION_MISSING)
                startServices(alarmPermissionMissing)
            }

            arePushersActive -> {
                setPushNotificationState(LISTENING)
                startServices(alarmPermissionMissing)
            }

            else -> {
                stopServices()
            }
        }
    }

    private fun getPushCapableAccounts(): Set<LegacyAccount> {
        return accountManager.findAll()
            .asSequence()
            .filter { account -> backendManager.getBackend(account.id).isPushCapable }
            .toSet()
    }

    private fun setPushNotificationState(notificationState: PushNotificationState) {
        pushNotificationManager.notificationState = notificationState
    }

    private fun startServices(alarmPermissionMissing: Boolean) {
        isServiceWanted = true
        pushServiceManager.start()
        bootCompleteManager.enableReceiver()
        registerAutoSyncListener()
        registerConnectivityChangeListener()
        registerAlarmPermissionListener(alarmPermissionMissing)
        connectivityManager.start()
    }

    private fun stopServices(keepBootReceiver: Boolean = false) {
        isServiceWanted = false
        pushServiceManager.stop()
        if (keepBootReceiver) bootCompleteManager.enableReceiver() else bootCompleteManager.disableReceiver()
        autoSyncManager.unregisterListener()
        unregisterConnectivityChangeListener()
        alarmPermissionManager.unregisterListener()
        connectivityManager.stop()
    }

    private fun registerAutoSyncListener() {
        if (autoSyncManager.respectSystemAutoSync) {
            autoSyncManager.registerListener(autoSyncListener)
        } else {
            autoSyncManager.unregisterListener()
        }
    }

    private fun registerConnectivityChangeListener() {
        connectivityManager.addListener(connectivityChangeListener)
    }

    private fun unregisterConnectivityChangeListener() {
        connectivityManager.removeListener(connectivityChangeListener)
    }

    private fun registerAlarmPermissionListener(alarmPermissionMissing: Boolean) {
        if (alarmPermissionMissing) {
            alarmPermissionManager.registerListener(alarmPermissionListener)
        } else {
            alarmPermissionManager.unregisterListener()
        }
    }

    private fun updatePushEnabledListeners(accounts: Set<LegacyAccount>) {
        synchronized(lock) {
            // Stop listening to push enabled changes in accounts we no longer monitor
            val accountIds = accounts.mapToSet { it.id }
            val iterator = pushEnabledCollectorJobs.iterator()
            while (iterator.hasNext()) {
                val (accountId, collectorJob) = iterator.next()
                if (accountId !in accountIds) {
                    Log.v(TAG, "..Stopping to listen for push enabled changes in account: %s", accountId)
                    iterator.remove()
                    collectorJob.cancel()
                }
            }

            // Start "push enabled" state collector jobs for new accounts to monitor
            val newAccounts = accounts.filterNot { account -> pushEnabledCollectorJobs.containsKey(account.id) }
            for (account in newAccounts) {
                pushEnabledCollectorJobs[account.id] = coroutineScope.launch(coroutineDispatcher) {
                    Log.v(TAG, "..Starting to listen for push enabled changes in account: %s", account.id)
                    pushFolderTrackingRepository.observeEnabled(account.id)
                        .collect {
                            updatePushers()
                        }
                }
            }
        }
    }
}

/**
 * Returns the accounts whose push can run with the current exact alarm permission. Only backends that require exact
 * alarms (IMAP IDLE) are gated; the others keep pushing without the permission.
 */
internal fun <T> Set<T>.filterByExactAlarmPermission(
    canScheduleExactAlarms: Boolean,
    requiresExactAlarms: (T) -> Boolean,
): Set<T> {
    return if (canScheduleExactAlarms) this else filterNotTo(mutableSetOf(), requiresExactAlarms)
}

fun BackgroundOps.toBackgroundSync(): BackgroundSync {
    return when (this) {
        BackgroundOps.ALWAYS -> BackgroundSync.ALWAYS
        BackgroundOps.NEVER -> BackgroundSync.NEVER
        BackgroundOps.WHEN_CHECKED_AUTO_SYNC -> BackgroundSync.FOLLOW_SYSTEM_AUTO_SYNC
    }
}
