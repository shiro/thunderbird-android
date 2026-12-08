package com.fsck.k9.controller.push

import org.koin.dsl.module

internal val controllerPushDiModule = module {
    single { PushServiceManager(context = get()) }
    single { BootCompleteManager(context = get()) }
    single { AutoSyncManager(context = get(), generalSettingsManager = get()) }
    single { PushHealthTracker(pushTransportManager = get(), clock = get()) }
    single {
        AccountPushControllerFactory(
            backendManager = get(),
            messagingController = get(),
            pushFolderTrackingRepository = get(),
            pushFoldersQueryRepository = get(),
            pushHealthTracker = get(),
            logger = get(),
        )
    }
    single {
        PushController(
            accountManager = get(),
            generalSettingsManager = get(),
            backendManager = get(),
            pushServiceManager = get(),
            bootCompleteManager = get(),
            autoSyncManager = get(),
            alarmPermissionManager = get(),
            pushNotificationManager = get(),
            connectivityManager = get(),
            accountPushControllerFactory = get(),
            pushFolderTrackingRepository = get(),
            pushTransportManager = get(),
        )
    }

    single<AlarmPermissionManager> { AlarmPermissionManager(context = get(), alarmManager = get()) }
}
