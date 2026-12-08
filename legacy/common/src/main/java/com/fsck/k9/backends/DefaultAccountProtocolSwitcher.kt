package com.fsck.k9.backends

import com.fsck.k9.backend.jmap.JmapServerSettingsValidator
import com.fsck.k9.mail.AuthType
import com.fsck.k9.mail.ConnectionSecurity
import com.fsck.k9.mail.ServerSettings
import com.fsck.k9.mail.server.ServerSettingsValidationResult
import com.fsck.k9.mail.server.ServerSettingsValidator
import com.fsck.k9.mail.store.imap.ImapStoreSettings
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import net.thunderbird.core.android.account.AccountProtocolSwitcher
import net.thunderbird.core.android.account.LegacyAccountManager
import net.thunderbird.core.common.mail.Protocols
import net.thunderbird.feature.account.AccountId

/**
 * Access to the local data of an account that is affected when switching protocols.
 */
interface ProtocolSwitchLocalData {
    suspend fun hasPendingChanges(accountId: AccountId): Boolean

    /** Remove cached folders/messages and pending commands; also drops cached backend. */
    suspend fun clear(accountId: AccountId)

    /** Start folder list refresh and sync. */
    fun startSync(accountId: AccountId)
}

@Suppress("TooManyFunctions")
class DefaultAccountProtocolSwitcher(
    private val accountManager: LegacyAccountManager,
    private val localData: ProtocolSwitchLocalData,
    private val validator: ServerSettingsValidator = JmapServerSettingsValidator(),
    private val imapValidator: ServerSettingsValidator,
    private val smtpValidator: ServerSettingsValidator,
) : AccountProtocolSwitcher {

    override suspend fun detectEndpoint(accountId: AccountId): String? {
        val account = accountManager.findById(accountId) ?: return null
        val incoming = account.incomingServerSettings
        val candidates = buildList {
            add("https://${incoming.host}")
            account.email.substringAfter('@', "").takeIf { it.isNotBlank() }?.let { add("https://$it") }
            add("http://${incoming.host}:8080")
        }.distinct()

        return candidates.firstOrNull { isValid(incoming, it) }
    }

    override suspend fun validateEndpoint(accountId: AccountId, serverUrl: String): Boolean {
        val incoming = accountManager.findById(accountId)?.incomingServerSettings ?: return false
        return isValid(incoming, serverUrl.trim())
    }

    override suspend fun hasPendingChanges(accountId: AccountId): Boolean = localData.hasPendingChanges(accountId)

    @Suppress("ReturnCount")
    override suspend fun validateImapSettings(accountId: AccountId): Boolean {
        val account = accountManager.findById(accountId) ?: return false
        val (incoming, outgoing) = imapSettingsFor(account.incomingServerSettings) ?: return false

        return withContext(Dispatchers.IO) {
            imapValidator.checkServerSettings(incoming, null) is ServerSettingsValidationResult.Success &&
                smtpValidator.checkServerSettings(outgoing, null) is ServerSettingsValidationResult.Success
        }
    }

    override suspend fun switchToJmap(accountId: AccountId, serverUrl: String) {
        val account = accountManager.findById(accountId) ?: return
        val previousIncoming = account.incomingServerSettings
        val previousOutgoing = account.outgoingServerSettings
        val saved = saveSettings(PREFIX_INCOMING, previousIncoming) + saveSettings(PREFIX_OUTGOING, previousOutgoing)
        val settings = buildSettings(previousIncoming, serverUrl.trim()).copy(extra = saved)

        switchTo(accountId, settings, settings)
    }

    override suspend fun switchToImap(accountId: AccountId) {
        val account = accountManager.findById(accountId) ?: return
        val (incoming, outgoing) = imapSettingsFor(account.incomingServerSettings) ?: return

        switchTo(accountId, incoming, outgoing)
    }

    private suspend fun switchTo(accountId: AccountId, incoming: ServerSettings, outgoing: ServerSettings) {
        localData.clear(accountId)
        accountManager.update(accountId) { current ->
            current.copy(
                incomingServerSettings = incoming,
                outgoingServerSettings = outgoing,
                inboxFolderId = null,
                draftsFolderId = null,
                sentFolderId = null,
                trashFolderId = null,
                archiveFolderId = null,
                spamFolderId = null,
                autoExpandFolderId = null,
                lastFolderListRefreshTime = 0,
            )
        }
        localData.startSync(accountId)
    }

    /** Returns the IMAP/SMTP settings to use for the JMAP account described by [jmap]. */
    @Suppress("ReturnCount")
    private fun imapSettingsFor(jmap: ServerSettings): Pair<ServerSettings, ServerSettings>? {
        val saved = restoreSettings(PREFIX_INCOMING, jmap.extra)
        val savedOutgoing = restoreSettings(PREFIX_OUTGOING, jmap.extra)
        if (saved != null && savedOutgoing != null) return saved to savedOutgoing

        val host = runCatching { URI(jmap.host.trim()).host }.getOrNull()?.takeIf { it.isNotBlank() } ?: return null
        val incoming = ServerSettings(
            type = Protocols.IMAP,
            host = host,
            port = IMAP_PORT,
            connectionSecurity = ConnectionSecurity.SSL_TLS_REQUIRED,
            authenticationType = AuthType.PLAIN,
            username = jmap.username,
            password = jmap.password,
            clientCertificateAlias = null,
            extra = ImapStoreSettings.createExtra(
                autoDetectNamespace = true,
                pathPrefix = null,
                useCompression = true,
                sendClientInfo = true,
            ),
        )
        val outgoing = incoming.copy(type = Protocols.SMTP, port = SMTP_PORT, extra = emptyMap())
        return incoming to outgoing
    }

    private fun saveSettings(prefix: String, settings: ServerSettings): Map<String, String?> = buildMap {
        put(prefix + KEY_TYPE, settings.type)
        put(prefix + KEY_HOST, settings.host)
        put(prefix + KEY_PORT, settings.port.toString())
        put(prefix + KEY_CONNECTION_SECURITY, settings.connectionSecurity.name)
        put(prefix + KEY_AUTHENTICATION_TYPE, settings.authenticationType.name)
        put(prefix + KEY_USERNAME, settings.username)
        put(prefix + KEY_PASSWORD, settings.password)
        put(prefix + KEY_CLIENT_CERTIFICATE_ALIAS, settings.clientCertificateAlias)
        settings.extra.forEach { (key, value) -> put(prefix + KEY_EXTRA + key, value) }
    }

    @Suppress("ReturnCount", "SwallowedException")
    private fun restoreSettings(prefix: String, extra: Map<String, String?>): ServerSettings? {
        fun value(key: String) = extra[prefix + key]
        return try {
            ServerSettings(
                type = value(KEY_TYPE) ?: return null,
                host = value(KEY_HOST) ?: return null,
                port = value(KEY_PORT)?.toInt() ?: return null,
                connectionSecurity = ConnectionSecurity.valueOf(value(KEY_CONNECTION_SECURITY) ?: return null),
                authenticationType = AuthType.valueOf(value(KEY_AUTHENTICATION_TYPE) ?: return null),
                username = value(KEY_USERNAME) ?: return null,
                password = value(KEY_PASSWORD),
                clientCertificateAlias = value(KEY_CLIENT_CERTIFICATE_ALIAS),
                extra = extra.filterKeys { it.startsWith(prefix + KEY_EXTRA) }
                    .mapKeys { it.key.removePrefix(prefix + KEY_EXTRA) },
            )
        } catch (e: IllegalArgumentException) {
            null
        }
    }

    private suspend fun isValid(incoming: ServerSettings, url: String): Boolean = withContext(Dispatchers.IO) {
        validator.checkServerSettings(buildSettings(incoming, url), null) is ServerSettingsValidationResult.Success
    }

    private fun buildSettings(incoming: ServerSettings, url: String): ServerSettings {
        val tls = url.startsWith("https://", ignoreCase = true)
        return ServerSettings(
            type = Protocols.JMAP,
            host = url,
            port = if (tls) 443 else 80,
            connectionSecurity = if (tls) ConnectionSecurity.SSL_TLS_REQUIRED else ConnectionSecurity.NONE,
            authenticationType = AuthType.PLAIN,
            username = incoming.username,
            password = incoming.password,
            clientCertificateAlias = null,
        )
    }

    private companion object {
        const val IMAP_PORT = 993
        const val SMTP_PORT = 465
        const val PREFIX_INCOMING = "previous.incoming."
        const val PREFIX_OUTGOING = "previous.outgoing."
        const val KEY_TYPE = "type"
        const val KEY_HOST = "host"
        const val KEY_PORT = "port"
        const val KEY_CONNECTION_SECURITY = "connectionSecurity"
        const val KEY_AUTHENTICATION_TYPE = "authenticationType"
        const val KEY_USERNAME = "username"
        const val KEY_PASSWORD = "password"
        const val KEY_CLIENT_CERTIFICATE_ALIAS = "clientCertificateAlias"
        const val KEY_EXTRA = "extra."
    }
}
