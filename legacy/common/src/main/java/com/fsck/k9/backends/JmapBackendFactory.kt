package com.fsck.k9.backends

import com.fsck.k9.backend.api.Backend
import com.fsck.k9.backend.api.BackendAlarmScheduler
import com.fsck.k9.backend.jmap.JmapBackend
import com.fsck.k9.backend.jmap.JmapConfig
import com.fsck.k9.backend.jmap.toJmapSessionUrl
import com.fsck.k9.mail.power.PowerManager
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import net.thunderbird.backend.api.BackendFactory
import net.thunderbird.backend.api.BackendStorageFactory
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.android.account.LegacyAccountManager
import net.thunderbird.feature.account.AccountId
import okhttp3.OkHttpClient

interface JmapBackendFactory : BackendFactory

class DefaultJmapBackendFactory(
    private val accountManager: LegacyAccountManager,
    private val backendStorageFactory: BackendStorageFactory,
    private val powerManager: PowerManager,
    private val alarmScheduler: BackendAlarmScheduler,
    private val okHttpClient: OkHttpClient,
    private val logger: Logger,
) : JmapBackendFactory {
    override fun createBackend(accountId: AccountId): Backend {
        val account = accountManager.findById(accountId)
            ?: error("Account not found: $accountId")
        val serverSettings = account.incomingServerSettings
        val config = JmapConfig(
            username = serverSettings.username,
            password = serverSettings.password.orEmpty(),
            baseUrl = serverSettings.toJmapSessionUrl() ?: error("Invalid JMAP server settings"),
            isSubscribedFoldersOnly = { accountManager.findById(accountId)?.isSubscribedFoldersOnly ?: false },
            pingIntervalMinutesFlow = accountManager.observeById(accountId)
                .filterNotNull()
                .map { it.idleRefreshMinutes }
                .distinctUntilChanged(),
        )
        val backendStorage = backendStorageFactory.createBackendStorage(accountId)
        return JmapBackend(
            accountId.toString(),
            backendStorage,
            okHttpClient,
            config,
            powerManager,
            alarmScheduler,
            logger,
        )
    }
}
