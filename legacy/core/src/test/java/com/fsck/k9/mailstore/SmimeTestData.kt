package com.fsck.k9.mailstore

import java.math.BigInteger
import java.security.KeyPairGenerator
import java.util.Base64
import java.util.Date
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.cms.CMSAlgorithm
import org.bouncycastle.cms.CMSEnvelopedDataGenerator
import org.bouncycastle.cms.CMSProcessableByteArray
import org.bouncycastle.cms.jcajce.JceCMSContentEncryptorBuilder
import org.bouncycastle.cms.jcajce.JceKeyTransRecipientInfoGenerator
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder

object SmimeTestData {
    fun createKey(name: String): SmimeKey {
        val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val certificateHolder = JcaX509v3CertificateBuilder(
            X500Name(name),
            BigInteger.valueOf(now),
            Date(now - 60_000),
            Date(now + 3_600_000),
            X500Name(name),
            keyPair.public,
        ).build(JcaContentSignerBuilder("SHA256withRSA").build(keyPair.private))
        val certificate = JcaX509CertificateConverter().getCertificate(certificateHolder)
        return SmimeKey(keyPair.private, certificate)
    }

    /**
     * Returns the raw S/MIME message (CRLF line endings) with a multipart/alternative body encrypted for [recipientKey].
     */
    fun createEncryptedMessageText(recipientKey: SmimeKey): String {
        val innerEntity = """
            Content-Type: multipart/alternative; boundary="inner"

            --inner
            Content-Type: text/plain; charset=utf-8

            Hello encrypted world
            --inner
            Content-Type: text/html; charset=utf-8

            <p>Hello encrypted world</p>
            --inner--
        """.trimIndent().replace("\n", "\r\n")

        val generator = CMSEnvelopedDataGenerator().apply {
            addRecipientInfoGenerator(JceKeyTransRecipientInfoGenerator(recipientKey.certificate))
        }
        val envelopedData = generator.generate(
            CMSProcessableByteArray(innerEntity.toByteArray()),
            JceCMSContentEncryptorBuilder(CMSAlgorithm.AES256_CBC).build(),
        )
        val encoded = Base64.getMimeEncoder(76, "\n".toByteArray()).encodeToString(envelopedData.encoded)

        return """
            |From: alice@example.com
            |To: bob@example.com
            |Subject: Secret subject
            |MIME-Version: 1.0
            |Content-Type: application/pkcs7-mime; smime-type=enveloped-data;
            | name="smime.p7m"
            |Content-Transfer-Encoding: base64
            |Content-Disposition: attachment; filename="smime.p7m"
            |
            |$encoded
        """.trimMargin().replace("\n", "\r\n")
    }
}
