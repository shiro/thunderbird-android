package net.thunderbird.feature.account.settings.impl.ui.general

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.fsck.k9.mail.AuthType
import com.fsck.k9.mail.ConnectionSecurity
import com.fsck.k9.mail.ServerSettings
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.components.core.outcome.Outcome
import net.thunderbird.components.ui.testing.coroutines.MainDispatcherHelper
import net.thunderbird.core.android.account.Identity
import net.thunderbird.core.android.account.LegacyAccount
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.AccountIdFactory
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.Event
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.ProtocolSwitchState
import net.thunderbird.feature.account.settings.impl.ui.general.GeneralSettingsContract.ProtocolSwitchTarget
import net.thunderbird.feature.account.storage.profile.AvatarDto
import net.thunderbird.feature.account.storage.profile.AvatarTypeDto
import net.thunderbird.feature.account.storage.profile.ProfileDto

internal class GeneralSettingsProtocolSwitchTest {
    private val mainDispatcher = MainDispatcherHelper()

    @BeforeTest
    fun setUp() = mainDispatcher.setUp()

    @AfterTest
    fun tearDown() = mainDispatcher.tearDown()

    @Test
    fun `should expose current protocol`() = runTest {
        val vm = createViewModel(type = "pop3")
        advanceUntilIdle()

        assertThat(vm.state.value.protocol?.id).isEqualTo("pop3")
    }

    @Test
    fun `should switch to JMAP directly when endpoint found and no pending changes`() = runTest {
        val switcher = FakeAccountProtocolSwitcher(endpoint = "https://jmap.example.org")
        val vm = createViewModel(switcher = switcher)
        advanceUntilIdle()

        vm.event(Event.OnProtocolChange("jmap"))
        advanceUntilIdle()

        assertThat(switcher.switchedToJmap).isEqualTo("https://jmap.example.org")
        assertThat(vm.state.value.protocol?.id).isEqualTo("jmap")
        assertThat(vm.state.value.protocolSwitch).isEqualTo(ProtocolSwitchState.Idle)
    }

    @Test
    fun `should ask for confirmation when there are pending changes and keep protocol on cancel`() = runTest {
        val switcher = FakeAccountProtocolSwitcher(endpoint = "https://jmap.example.org", pending = true)
        val vm = createViewModel(switcher = switcher)
        advanceUntilIdle()

        vm.event(Event.OnProtocolChange("jmap"))
        advanceUntilIdle()

        assertThat(vm.state.value.protocolSwitch)
            .isEqualTo(ProtocolSwitchState.ConfirmDiscard(ProtocolSwitchTarget.Jmap("https://jmap.example.org")))
        assertThat(switcher.switchedToJmap).isEqualTo(null)

        vm.event(Event.OnProtocolSwitchDismiss)
        advanceUntilIdle()

        assertThat(vm.state.value.protocolSwitch).isEqualTo(ProtocolSwitchState.Idle)
        assertThat(vm.state.value.protocol?.id).isEqualTo("imap")
    }

    @Test
    fun `should confirm switch to JMAP after pending changes warning`() = runTest {
        val switcher = FakeAccountProtocolSwitcher(endpoint = "https://jmap.example.org", pending = true)
        val vm = createViewModel(switcher = switcher)
        advanceUntilIdle()

        vm.event(Event.OnProtocolChange("jmap"))
        advanceUntilIdle()
        vm.event(Event.OnProtocolSwitchConfirm(ProtocolSwitchTarget.Jmap("https://jmap.example.org")))
        advanceUntilIdle()

        assertThat(switcher.switchedToJmap).isEqualTo("https://jmap.example.org")
    }

    @Test
    fun `should ask for url when detection fails and show error for invalid url`() = runTest {
        val switcher = FakeAccountProtocolSwitcher(endpoint = null)
        val vm = createViewModel(switcher = switcher)
        advanceUntilIdle()

        vm.event(Event.OnProtocolChange("jmap"))
        advanceUntilIdle()
        assertThat(vm.state.value.protocolSwitch)
            .isEqualTo(ProtocolSwitchState.NeedUrl(url = "https://imap.example.com", hasError = false))

        vm.event(Event.OnJmapUrlSubmit("https://bad.example"))
        advanceUntilIdle()
        assertThat(vm.state.value.protocolSwitch)
            .isEqualTo(ProtocolSwitchState.NeedUrl(url = "https://bad.example", hasError = true))
        assertThat(switcher.switchedToJmap).isEqualTo(null)
    }

    @Test
    fun `should switch to IMAP when settings are valid`() = runTest {
        val switcher = FakeAccountProtocolSwitcher()
        val vm = createViewModel(type = "jmap", switcher = switcher)
        advanceUntilIdle()

        vm.event(Event.OnProtocolChange("imap"))
        advanceUntilIdle()

        assertThat(switcher.switchedToImap).isTrue()
        assertThat(vm.state.value.protocol?.id).isEqualTo("imap")
    }

    @Test
    fun `should show error and not switch when IMAP settings are invalid`() = runTest {
        val switcher = FakeAccountProtocolSwitcher(imapValid = false)
        val vm = createViewModel(type = "jmap", switcher = switcher)
        advanceUntilIdle()

        vm.event(Event.OnProtocolChange("imap"))
        advanceUntilIdle()

        assertThat(switcher.switchedToImap).isFalse()
        assertThat(vm.state.value.protocolSwitch).isEqualTo(ProtocolSwitchState.ImapValidationFailed)
        assertThat(vm.state.value.protocol?.id).isEqualTo("jmap")
    }

    @Test
    fun `should do nothing when selecting current protocol`() = runTest {
        val switcher = FakeAccountProtocolSwitcher(endpoint = "https://jmap.example.org")
        val vm = createViewModel(switcher = switcher)
        advanceUntilIdle()

        vm.event(Event.OnProtocolChange("imap"))
        advanceUntilIdle()

        assertThat(vm.state.value.protocolSwitch).isEqualTo(ProtocolSwitchState.Idle)
        assertThat(switcher.switchedToImap).isFalse()
    }

    private fun createViewModel(
        type: String = "imap",
        switcher: FakeAccountProtocolSwitcher = FakeAccountProtocolSwitcher(),
    ) = GeneralSettingsViewModel(
        accountId = AccountIdFactory.create(),
        getAccountName = { emptyFlow() },
        getAccountProfile = { emptyFlow() },
        updateGeneralSettings = { _, _ -> Outcome.success(Unit) },
        updateAvatarImage = { _, _ -> error("not used") },
        getLegacyAccount = { Outcome.success(account(it, type)) },
        protocolSwitcher = switcher,
        logger = TestLogger(),
    )

    private fun account(accountId: AccountId, type: String): LegacyAccount {
        val settings = ServerSettings(
            type = type,
            host = "imap.example.com",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "test",
            password = "pass",
            clientCertificateAlias = null,
        )
        return LegacyAccount(
            id = accountId,
            name = "Account",
            email = "test@example.com",
            profile = ProfileDto(
                id = accountId,
                name = "Account",
                color = -1,
                avatar = AvatarDto(accountId, AvatarTypeDto.MONOGRAM, "AC", null, null),
            ),
            incomingServerSettings = settings,
            outgoingServerSettings = settings.copy(type = "smtp"),
            identities = listOf(Identity(email = "test@example.com")),
        )
    }
}
