package net.thunderbird.feature.account.settings

import kotlin.test.Test
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.android.account.AccountProtocolSwitcher
import net.thunderbird.core.common.resources.StringsResourceManager
import net.thunderbird.feature.account.AccountCapabilities
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract
import net.thunderbird.feature.push.PushTransportManager
import org.koin.core.annotation.KoinExperimentalAPI
import org.koin.test.verify.verify

internal class FeatureAccountSettingsDiModuleTest {

    @OptIn(KoinExperimentalAPI::class)
    @Test
    fun `should hava a valid di module`() {
        featureAccountSettingsDiModule.verify(
            extraTypes = listOf(
                AccountId::class,
                AccountCapabilities::class,
                GeneralSettingsContract.State::class,
                Logger::class,
                AccountProtocolSwitcher::class,
                StringsResourceManager::class,
                PushTransportManager::class,
            ),
        )
    }
}
