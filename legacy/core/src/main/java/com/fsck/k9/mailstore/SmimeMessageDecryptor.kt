package com.fsck.k9.mailstore

import android.content.Context
import android.security.KeyChain
import com.fsck.k9.mail.Message
import com.fsck.k9.mail.Multipart
import com.fsck.k9.mail.internet.MimeMessage
import com.fsck.k9.mail.internet.MimeUtility
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Locale
import net.thunderbird.components.core.logging.Logger
import org.bouncycastle.asn1.ASN1Primitive
import org.bouncycastle.asn1.cms.CMSObjectIdentifiers
import org.bouncycastle.asn1.cms.ContentInfo
import org.bouncycastle.cms.CMSAuthEnvelopedData
import org.bouncycastle.cms.CMSEnvelopedData
import org.bouncycastle.cms.jcajce.JceKeyTransAuthEnvelopedRecipient
import org.bouncycastle.cms.jcajce.JceKeyTransEnvelopedRecipient
import org.bouncycastle.cms.jcajce.JceKeyTransRecipient
import org.bouncycastle.cms.jcajce.JceKeyTransRecipientId

private const val TAG = "SmimeMessageDecryptor"

data class SmimeKey(val privateKey: PrivateKey, val certificate: X509Certificate)

fun interface SmimeKeyProvider {
    fun getKey(alias: String): SmimeKey?
}

/**
 * Loads S/MIME keys from the Android system key store. Access to an alias has to be granted by the user first
 * (see `KeyChain.choosePrivateKeyAlias`). Must not be called on the main thread.
 */
class KeyChainSmimeKeyProvider(private val context: Context) : SmimeKeyProvider {
    override fun getKey(alias: String): SmimeKey? {
        val privateKey = KeyChain.getPrivateKey(context, alias)
        val certificate = KeyChain.getCertificateChain(context, alias)?.firstOrNull()
        return if (privateKey != null && certificate != null) SmimeKey(privateKey, certificate) else null
    }
}

/**
 * Replaces the content of an S/MIME encrypted message (`application/pkcs7-mime` enveloped-data or
 * authEnveloped-data) with the decrypted MIME entity, so it is stored, indexed and displayed like any unencrypted
 * message. Messages that are not encrypted, or that can't be decrypted, are left untouched.
 */
class SmimeMessageDecryptor(
    private val keyProvider: SmimeKeyProvider,
    private val logger: Logger,
) {
    /**
     * Returns `true` if the message was decrypted and its content replaced.
     */
    // A broken or malicious message must never break sync; it is then stored as received.
    @Suppress("TooGenericExceptionCaught")
    fun decrypt(message: Message, keyAlias: String?): Boolean {
        if (keyAlias.isNullOrEmpty() || !isSmimeEncrypted(message)) return false

        return try {
            val key = keyProvider.getKey(keyAlias)
            val decryptedEntity = key?.let { decryptContent(message, it) }
            if (key == null) logger.warn(TAG) { "S/MIME key not available" }
            decryptedEntity?.let { replaceContent(message, it) } != null
        } catch (e: Exception) {
            logger.warn(tag = TAG, throwable = e) { "Failed to decrypt S/MIME message" }
            false
        }
    }

    private fun isSmimeEncrypted(message: Message): Boolean {
        val mimeType = message.mimeType.lowercase(Locale.ROOT)
        return (mimeType == "application/pkcs7-mime" || mimeType == "application/x-pkcs7-mime") &&
            message.body != null
    }

    private fun decryptContent(message: Message, key: SmimeKey): ByteArray? {
        val data = MimeUtility.decodeBody(message.body).use { it.readBytes() }
        val contentInfo = ContentInfo.getInstance(ASN1Primitive.fromByteArray(data))
        val recipientId = JceKeyTransRecipientId(key.certificate)

        val (recipientInfo, recipient) = when (contentInfo.contentType) {
            CMSObjectIdentifiers.envelopedData -> {
                CMSEnvelopedData(contentInfo).recipientInfos.get(recipientId) to
                    JceKeyTransEnvelopedRecipient(key.privateKey)
            }
            CMSObjectIdentifiers.authEnvelopedData -> {
                CMSAuthEnvelopedData(contentInfo).recipientInfos.get(recipientId) to
                    JceKeyTransAuthEnvelopedRecipient(key.privateKey)
            }
            // e.g. opaque signed-data; not encrypted
            else -> null to null
        }

        if (recipient != null && recipientInfo == null) {
            logger.warn(TAG) { "S/MIME message is not encrypted for the configured key" }
        }

        // Keys from the Android key store can't be exported; let the platform pick the matching provider.
        (recipient as? JceKeyTransRecipient)?.setMustProduceEncodableUnwrappedKey(true)
        return if (recipientInfo != null && recipient != null) recipientInfo.getContent(recipient) else null
    }

    private fun replaceContent(message: Message, decryptedEntity: ByteArray) {
        val entity = MimeMessage.parseMimeMessage(decryptedEntity.inputStream(), true)

        message.headers.map { it.name }
            .filter { it.isContentHeader() }
            .distinct()
            .forEach { message.removeHeader(it) }

        entity.headers
            .filter { it.name.isContentHeader() }
            .forEach { message.addRawHeader(it.name, "${it.name}: ${it.value}") }

        val body = entity.body
        if (body is Multipart) body.setParent(message)
        message.body = body
    }

    private fun String.isContentHeader() = lowercase(Locale.ROOT).startsWith("content-")
}
