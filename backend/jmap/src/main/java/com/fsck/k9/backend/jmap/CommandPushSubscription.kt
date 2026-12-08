package com.fsck.k9.backend.jmap

import com.fsck.k9.backend.api.PushSubscriptionKeys
import com.fsck.k9.backend.api.PushVerification
import com.fsck.k9.mail.AuthenticationFailedException
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import java.time.Instant
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.common.exception.MessagingException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.client.http.HttpAuthentication

private const val TAG = "CommandPushSubscription"
private const val CREATION_ID = "push"
private const val CORE_CAPABILITY = "urn:ietf:params:jmap:core"
private const val HTTP_UNAUTHORIZED = 401

private val jsonAdapter: JsonAdapter<Map<String, Any?>> by lazy {
    Moshi.Builder().build().adapter(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))
}

/**
 * JMAP `PushSubscription` (RFC 8620 §7.2).
 *
 * Uses plain JMAP requests because jmap-client 0.3.1 requires an `accountId` (push subscriptions belong to the session,
 * not to an account), parses `PushSubscription/set` responses like `/get` responses and serializes dates in a non-JMAP
 * format.
 */
internal class CommandPushSubscription(
    private val jmapClient: JmapClient,
    private val okHttpClient: OkHttpClient,
    private val httpAuthentication: HttpAuthentication,
    private val logger: Logger,
) {
    fun createPushSubscription(deviceClientId: String, url: String, keys: PushSubscriptionKeys): String {
        val staleIds = call(listOf("PushSubscription/get", emptyMap<String, Any>(), "0"))
            .single()
            .list()
            .filter { it["deviceClientId"] == deviceClientId }
            .mapNotNull { it["id"] as? String }
        logger.debug(tag = TAG) { "Creating push subscription, replacing ${staleIds.size}" }

        val subscription = mapOf(
            "deviceClientId" to deviceClientId,
            "url" to url,
            "keys" to mapOf("p256dh" to keys.p256dh, "auth" to keys.auth),
            "types" to listOf("Email", "Mailbox"),
        )
        val arguments = buildMap {
            put("create", mapOf(CREATION_ID to subscription))
            if (staleIds.isNotEmpty()) put("destroy", staleIds)
        }
        val response = call(listOf("PushSubscription/set", arguments, "0")).single()
        response.throwIfFailed("notCreated", CREATION_ID)
        val created = (response["created"] as? Map<*, *>)?.get(CREATION_ID) as? Map<*, *>
        return created?.get("id") as? String ?: throw MessagingException("Push subscription wasn't created", true)
    }

    fun verifyPushSubscription(subscriptionId: String, verificationCode: String, expiresAtMillis: Long): Long? {
        logger.debug(tag = TAG) { "Verifying push subscription" }
        val patch = mapOf("verificationCode" to verificationCode, "expires" to expiresAtMillis.toUtcDate())
        return updateAndGet(subscriptionId, patch).expiresAtMillis()
    }

    fun renewPushSubscription(subscriptionId: String, expiresAtMillis: Long): Long? {
        logger.debug(tag = TAG) { "Renewing push subscription" }
        val subscription = updateAndGet(subscriptionId, mapOf("expires" to expiresAtMillis.toUtcDate()))
        return subscription.expiresAtMillis()
    }

    fun destroyPushSubscription(subscriptionId: String) {
        logger.debug(tag = TAG) { "Destroying push subscription" }
        val response = call(listOf("PushSubscription/set", mapOf("destroy" to listOf(subscriptionId)), "0")).single()
        response.throwIfFailed("notDestroyed", subscriptionId)
    }

    private fun updateAndGet(subscriptionId: String, patch: Map<String, Any>): Map<*, *> {
        val (setResponse, getResponse) = call(
            listOf("PushSubscription/set", mapOf("update" to mapOf(subscriptionId to patch)), "0"),
            listOf("PushSubscription/get", mapOf("ids" to listOf(subscriptionId)), "1"),
        )
        setResponse.throwIfFailed("notUpdated", subscriptionId)
        return getResponse.list().firstOrNull { it["id"] == subscriptionId }
            ?: throw MessagingException("Push subscription not found", true)
    }

    /** Executes the method calls and returns the arguments of each response, in order. */
    @Suppress("ThrowsCount")
    private fun call(vararg methodCalls: List<Any>): List<Map<*, *>> {
        val session = jmapClient.session.futureGetOrThrow()
        val body = mapOf("using" to listOf(CORE_CAPABILITY), "methodCalls" to methodCalls.toList())
        val request = Request.Builder()
            .url(session.apiUrl)
            .post(jsonAdapter.toJson(body).toRequestBody("application/json".toMediaType()))
            .apply { httpAuthentication.authenticate(this) }
            .build()

        val root = okHttpClient.newCall(request).execute().use { response ->
            if (response.code == HTTP_UNAUTHORIZED) throw AuthenticationFailedException("Authentication failed")
            if (!response.isSuccessful) throw MessagingException("JMAP request failed: ${response.code}")
            jsonAdapter.fromJson(response.body.source())
        }

        val responses = (root?.get("methodResponses") as? List<*>)?.map { it as? List<*> }
        if (responses == null || responses.size != methodCalls.size) {
            throw MessagingException("Invalid JMAP response")
        }
        return responses.map { invocation ->
            val arguments = invocation?.getOrNull(1) as? Map<*, *> ?: throw MessagingException("Invalid JMAP response")
            if (invocation[0] == "error") throw MessagingException("JMAP error: ${arguments["type"]}", true)
            arguments
        }
    }

    private fun Map<*, *>.list(): List<Map<*, *>> = (this["list"] as? List<*>).orEmpty().filterIsInstance<Map<*, *>>()

    private fun Map<*, *>.throwIfFailed(property: String, id: String) {
        val error = (this[property] as? Map<*, *>)?.get(id) as? Map<*, *> ?: return
        throw MessagingException("Push subscription request failed: ${error["type"]}", true)
    }

    private fun Map<*, *>.expiresAtMillis(): Long? {
        val expires = this["expires"] as? String ?: return null
        return try {
            Instant.parse(expires).toEpochMilli()
        } catch (e: DateTimeParseException) {
            throw MessagingException("Invalid expiry date", e)
        }
    }

    private fun Long.toUtcDate(): String = Instant.ofEpochMilli(this).truncatedTo(ChronoUnit.SECONDS).toString()
}

/**
 * Parses a JMAP `PushVerification` object. Returns `null` for anything else.
 */
@Suppress("TooGenericExceptionCaught", "SwallowedException", "ReturnCount")
internal fun parsePushVerificationPayload(json: String): PushVerification? {
    return try {
        val root = jsonAdapter.fromJson(json) ?: return null
        if (root["@type"] != "PushVerification") return null
        val subscriptionId = root["pushSubscriptionId"] as? String ?: return null
        val verificationCode = root["verificationCode"] as? String ?: return null
        PushVerification(subscriptionId, verificationCode)
    } catch (e: Exception) {
        null
    }
}
