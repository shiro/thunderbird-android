package net.thunderbird.feature.push.internal

import androidx.work.WorkerParameters
import kotlin.time.ExperimentalTime
import net.thunderbird.feature.push.PushDistributorPrompt
import net.thunderbird.feature.push.PushTransportManager
import net.thunderbird.feature.push.internal.ui.DefaultPushDistributorPrompt
import org.koin.android.ext.koin.androidContext
import org.koin.dsl.binds
import org.koin.dsl.module

@OptIn(ExperimentalTime::class)
val featurePushDiModule = module {
    single<UnifiedPushStore> { SharedPreferencesUnifiedPushStore(androidContext()) }
    single<UnifiedPushDistributors> { AndroidUnifiedPushDistributors(androidContext()) }
    single<PushSubscriptionClient> { BackendPushSubscriptionClient(backendManager = get()) }
    single<PushWorkScheduler> { WorkManagerPushWorkScheduler(androidContext()) }

    single {
        UnifiedPushManager(
            store = get(),
            distributors = get(),
            client = get(),
            workScheduler = get(),
            clock = get(),
            logger = get(),
        )
    } binds arrayOf(PushTransportManager::class)

    single<PushDistributorPrompt> {
        DefaultPushDistributorPrompt(manager = get(), themeProvider = get())
    }

    factory {
        PushFolderSync(
            backendManager = get(),
            messagingController = get(),
            pushFoldersQueryRepository = get(),
            generalSettingsManager = get(),
            logger = get(),
        )
    }

    factory { (parameters: WorkerParameters) ->
        UnifiedPushWorker(
            manager = get(),
            pushFolderSync = get(),
            notificationController = get(),
            pushController = get(),
            logger = get(),
            context = androidContext(),
            parameters = parameters,
        )
    }
}
