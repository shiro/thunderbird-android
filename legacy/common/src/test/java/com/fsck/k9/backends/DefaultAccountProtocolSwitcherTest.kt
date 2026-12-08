package com.fsck.k9.backends

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.fsck.k9.mail.AuthType
import com.fsck.k9.mail.ConnectionSecurity
import com.fsck.k9.mail.ServerSettings
import com.fsck.k9.mail.oauth.AuthStateStorage
import com.fsck.k9.mail.server.ServerSettingsValidationResult
import com.fsck.k9.mail.server.ServerSettingsValidator
import kotlinx.coroutines.runBlocking
import net.thunderbird.core.android.account.Identity
import net.thunderbird.core.android.account.LegacyAccount
import net.thunderbird.core.android.account.fake.FakeLegacyAccountManager
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.AccountIdFactory
import net.thunderbird.feature.account.storage.profile.AvatarDto
import net.thunderbird.feature.account.storage.profile.AvatarTypeDto
import net.thunderbird.feature.account.storage.profile.ProfileDto
import org.junit.Test

class DefaultAccountProtocolSwitcherTest {
    private val account = createAccount(AccountIdFactory.create())
    private val accountManager = FakeLegacyAccountManager(listOf(account))
    private val validator = FakeValidator()
    private val localData = FakeLocalData()
    private val imapValidator = FakeValidator()
    private val smtpValidator = FakeValidator()
    private val testSubject = DefaultAccountProtocolSwitcher(
        accountManager = accountManager,
        localData = localData,
        validator = validator,
        imapValidator = imapValidator,
        smtpValidator = smtpValidator,
    )

    @Test
    fun `detectEndpoint should try candidates in order and return first working`() = runBlocking {
        validator.working = setOf("http://imap.example.org:8080", "https://example.com")

        val result = testSubject.detectEndpoint(account.id)

        assertThat(result).isEqualTo("https://example.com")
        assertThat(validator.checkedHosts).containsExactly("https://imap.example.org", "https://example.com")
    }

    @Test
    fun `detectEndpoint should return null when nothing works`() = runBlocking {
        val result = testSubject.detectEndpoint(account.id)

        assertThat(result).isNull()
        assertThat(validator.checkedHosts).containsExactly(
            "https://imap.example.org",
            "https://example.com",
            "http://imap.example.org:8080",
        )
    }

    @Test
    fun `validateEndpoint should reject URL not accepted by server`() = runBlocking {
        assertThat(testSubject.validateEndpoint(account.id, "https://nope.example")).isFalse()
    }

    @Test
    fun `switchToJmap should clear local data, update settings and start sync`() = runBlocking {
        testSubject.switchToJmap(account.id, "http://10.0.2.2:8080")

        val updated = accountManager.findById(account.id)!!
        assertThat(updated.incomingServerSettings.type).isEqualTo("jmap")
        assertThat(updated.incomingServerSettings.host).isEqualTo("http://10.0.2.2:8080")
        assertThat(updated.incomingServerSettings.username).isEqualTo("username")
        assertThat(updated.incomingServerSettings.password).isEqualTo("password")
        assertThat(updated.incomingServerSettings.authenticationType).isEqualTo(AuthType.PLAIN)
        assertThat(updated.outgoingServerSettings).isEqualTo(updated.incomingServerSettings)
        assertThat(updated.inboxFolderId).isNull()
        assertThat(localData.events).containsExactly("clear", "sync")
    }

    @Test
    fun `switchToImap should restore settings saved by switchToJmap exactly`() = runBlocking {
        val original = accountManager.findById(account.id)!!
        testSubject.switchToJmap(account.id, "http://10.0.2.2:8080")

        testSubject.switchToImap(account.id)

        val restored = accountManager.findById(account.id)!!
        assertThat(restored.incomingServerSettings).isEqualTo(original.incomingServerSettings)
        assertThat(restored.outgoingServerSettings).isEqualTo(original.outgoingServerSettings)
        assertThat(restored.inboxFolderId).isNull()
        assertThat(localData.events).containsExactly("clear", "sync", "clear", "sync")
    }

    @Test
    fun `switchToImap should derive settings from JMAP URL when nothing was saved`() = runBlocking {
        val jmap = jmapSettings("https://mail.example.net:8443/jmap")
        accountManager.update(account.id) {
            it.copy(incomingServerSettings = jmap, outgoingServerSettings = jmap)
        }

        testSubject.switchToImap(account.id)

        val updated = accountManager.findById(account.id)!!
        with(updated.incomingServerSettings) {
            assertThat(type).isEqualTo("imap")
            assertThat(host).isEqualTo("mail.example.net")
            assertThat(port).isEqualTo(993)
            assertThat(connectionSecurity).isEqualTo(ConnectionSecurity.SSL_TLS_REQUIRED)
            assertThat(authenticationType).isEqualTo(AuthType.PLAIN)
            assertThat(username).isEqualTo("username")
            assertThat(password).isEqualTo("password")
        }
        with(updated.outgoingServerSettings) {
            assertThat(type).isEqualTo("smtp")
            assertThat(host).isEqualTo("mail.example.net")
            assertThat(port).isEqualTo(465)
            assertThat(connectionSecurity).isEqualTo(ConnectionSecurity.SSL_TLS_REQUIRED)
        }
    }

    @Test
    fun `validateImapSettings should check both IMAP and SMTP`() = runBlocking {
        val jmap = jmapSettings("https://mail.example.net")
        accountManager.update(account.id) {
            it.copy(incomingServerSettings = jmap, outgoingServerSettings = jmap)
        }

        assertThat(testSubject.validateImapSettings(account.id)).isFalse()

        imapValidator.working = setOf("mail.example.net")
        assertThat(testSubject.validateImapSettings(account.id)).isFalse()

        smtpValidator.working = setOf("mail.example.net")
        assertThat(testSubject.validateImapSettings(account.id)).isTrue()
    }

    private fun jmapSettings(url: String) = ServerSettings(
        type = "jmap",
        host = url,
        port = 443,
        connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
        authenticationType = AuthType.PLAIN,
        username = "username",
        password = "password",
        clientCertificateAlias = null,
    )

    private class FakeValidator : ServerSettingsValidator {
        var working: Set<String> = emptySet()
        val checkedHosts = mutableListOf<String>()

        override fun checkServerSettings(
            serverSettings: ServerSettings,
            authStateStorage: AuthStateStorage?,
        ): ServerSettingsValidationResult {
            checkedHosts += serverSettings.host
            return if (serverSettings.host in working) {
                ServerSettingsValidationResult.Success
            } else {
                ServerSettingsValidationResult.ServerError("no")
            }
        }
    }

    private class FakeLocalData : ProtocolSwitchLocalData {
        val events = mutableListOf<String>()
        override suspend fun hasPendingChanges(accountId: AccountId) = false
        override suspend fun clear(accountId: AccountId) {
            events += "clear"
        }
        override fun startSync(accountId: AccountId) {
            events += "sync"
        }
    }

    private fun createAccount(accountId: AccountId): LegacyAccount {
        val serverSettings = ServerSettings(
            type = "imap",
            host = "imap.example.org",
            port = 993,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = "username",
            password = "password",
            clientCertificateAlias = null,
        )
        return LegacyAccount(
            id = accountId,
            name = "Account",
            email = "user@example.com",
            profile = ProfileDto(
                id = accountId,
                name = "Account",
                color = -1,
                avatar = AvatarDto(accountId, AvatarTypeDto.MONOGRAM, "AC", null, null),
            ),
            incomingServerSettings = serverSettings,
            outgoingServerSettings = serverSettings.copy(type = "smtp", port = 587),
            identities = listOf(Identity(email = "user@example.com")),
            inboxFolderId = 5L,
        )
    }
}
