package com.fsck.k9.backend.jmap

import com.fsck.k9.mail.ServerSettings
import com.fsck.k9.mail.oauth.AuthStateStorage
import com.fsck.k9.mail.server.ServerSettingsValidationResult
import com.fsck.k9.mail.server.ServerSettingsValidator
import java.io.IOException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.client.api.UnauthorizedException
import rs.ltt.jmap.common.entity.capability.MailAccountCapability

class JmapServerSettingsValidator : ServerSettingsValidator {
    @Suppress("TooGenericExceptionCaught")
    override fun checkServerSettings(
        serverSettings: ServerSettings,
        authStateStorage: AuthStateStorage?,
    ): ServerSettingsValidationResult {
        val sessionUrl = serverSettings.toJmapSessionUrl()?.toHttpUrlOrNull()
            ?: return ServerSettingsValidationResult.ServerError("Invalid JMAP server URL")

        return try {
            JmapClient(serverSettings.username, serverSettings.password.orEmpty(), sessionUrl).use { client ->
                val session = client.session.futureGetOrThrow()
                if (session.getAccounts(MailAccountCapability::class.java).isEmpty()) {
                    ServerSettingsValidationResult.ServerError("No JMAP mail account found")
                } else {
                    ServerSettingsValidationResult.Success
                }
            }
        } catch (e: UnauthorizedException) {
            ServerSettingsValidationResult.AuthenticationError(e.message)
        } catch (e: IOException) {
            ServerSettingsValidationResult.NetworkError(e)
        } catch (e: Exception) {
            ServerSettingsValidationResult.UnknownError(e)
        }
    }
}
