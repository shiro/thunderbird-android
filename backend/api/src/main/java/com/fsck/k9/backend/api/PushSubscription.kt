package com.fsck.k9.backend.api

/**
 * Web Push encryption keys of a push endpoint (RFC 8291), base64url encoded.
 */
data class PushSubscriptionKeys(
    val p256dh: String,
    val auth: String,
)

/**
 * A verification message the server posted to a new push subscription. See [Backend.verifyPushSubscription].
 */
data class PushVerification(
    val pushSubscriptionId: String,
    val verificationCode: String,
)
