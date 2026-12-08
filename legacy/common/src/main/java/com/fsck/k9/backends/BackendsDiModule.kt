package com.fsck.k9.backends

import com.fsck.k9.backend.BackendManager
import com.fsck.k9.backend.api.BackendAlarmScheduler
import com.fsck.k9.backend.imap.BackendIdleRefreshManager
import com.fsck.k9.backend.imap.SystemAlarmManager
import com.fsck.k9.backend.jmap.createJmapOkHttpClient
import com.fsck.k9.mail.oauth.OAuth2TokenProviderFactory
import com.fsck.k9.mail.store.imap.IdleRefreshManager
import com.fsck.k9.mail.store.imap.ImapServerSettingsValidator
import com.fsck.k9.mail.transport.smtp.SmtpServerSettingsValidator
import net.thunderbird.backend.api.BackendFactory
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.android.account.AccountProtocolSwitcher
import org.koin.core.qualifier.named
import org.koin.dsl.module

internal val backendsDiModule = module {
    single {
        val developmentBackends = get<Map<String, BackendFactory>>(named("developmentBackends"))
        BackendManager(
            backendFactories = mapOf(
                "imap" to get<ImapBackendFactory>(),
                "pop3" to get<Pop3BackendFactory>(),
                "jmap" to get<JmapBackendFactory>(),
            ) + developmentBackends,
            accountManager = get(),
        )
    }
    single<ImapBackendFactory> {
        DefaultImapBackendFactory(
            accountManager = get(),
            powerManager = get(),
            idleRefreshManager = get(),
            backendStorageFactory = get(),
            trustedSocketFactory = get(),
            context = get(),
            clientInfoAppName = get(named("ClientInfoAppName")),
            clientInfoAppVersion = get(named("ClientInfoAppVersion")),
            logger = get(),
        )
    }
    single<SystemAlarmManager> { AndroidAlarmManager(context = get(), alarmManager = get(), logger = get()) }
    single<IdleRefreshManager> { BackendIdleRefreshManager(alarmManager = get()) }
    single<BackendAlarmScheduler> {
        AndroidBackendAlarmScheduler(context = get(), alarmManager = get(), logger = get())
    }
    single<Pop3BackendFactory> {
        DefaultPop3BackendFactory(
            accountManager = get(),
            backendStorageFactory = get(),
            trustedSocketFactory = get(),
            logger = get(),
        )
    }
    single<ProtocolSwitchLocalData> {
        MessagingProtocolSwitchLocalData(
            localStoreProvider = get(),
            messageStoreManager = get(),
            outboxFolderManager = get(),
            backendManager = get(),
            messagingController = get(),
            pushTransportManager = get(),
        )
    }
    single<AccountProtocolSwitcher> {
        DefaultAccountProtocolSwitcher(
            accountManager = get(),
            localData = get(),
            imapValidator = ImapServerSettingsValidator(
                trustedSocketFactory = get(),
                oAuth2TokenProviderFactory = get(),
                clientInfoAppName = get(named("ClientInfoAppName")),
                clientInfoAppVersion = get(named("ClientInfoAppVersion")),
                logger = get(),
            ),
            smtpValidator = SmtpServerSettingsValidator(
                trustedSocketFactory = get(),
                oAuth2TokenProviderFactory = get(),
                logger = get(),
            ),
        )
    }
    single<JmapBackendFactory> {
        DefaultJmapBackendFactory(
            accountManager = get(),
            backendStorageFactory = get(),
            powerManager = get(),
            alarmScheduler = get(),
            okHttpClient = get(named("JmapOkHttpClient")),
            logger = get(),
        )
    }
    single(named("JmapOkHttpClient")) { createJmapOkHttpClient() }
    single<OAuth2TokenProviderFactory> { RealOAuth2TokenProviderFactory(context = get(), logger = get()) }
}
