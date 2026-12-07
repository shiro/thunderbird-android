package com.fsck.k9.mailstore

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.startsWith
import com.fsck.k9.mail.Message
import com.fsck.k9.mail.Multipart
import com.fsck.k9.mail.internet.BinaryTempFileBody
import com.fsck.k9.mail.internet.MimeMessage
import com.fsck.k9.mail.internet.MimeUtility
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.legacy.logging.Log
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SmimeMessageDecryptorTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    private val key = SmimeTestData.createKey("CN=Alice")
    private val otherKey = SmimeTestData.createKey("CN=Bob")
    private val testSubject = SmimeMessageDecryptor(
        keyProvider = { alias -> if (alias == KEY_ALIAS) key else null },
        logger = TestLogger(),
    )

    @Before
    fun setUp() {
        Log.logger = TestLogger()
        BinaryTempFileBody.setTempDirectory(temporaryFolder.root)
    }

    @Test
    fun `decrypt() should replace encrypted content with decrypted MIME entity`() {
        val message = createEncryptedMessage(key)

        testSubject.decrypt(message, KEY_ALIAS)

        assertThat(message.subject).isEqualTo("Secret subject")
        assertThat(message.mimeType).isEqualTo("multipart/alternative")
        val multipart = message.body
        assertThat(multipart).isInstanceOf<Multipart>()
        multipart as Multipart
        assertThat(multipart.parent).isEqualTo(message)
        assertThat(multipart.bodyParts.size).isEqualTo(2)
        assertThat(multipart.bodyParts[0].mimeType).isEqualTo("text/plain")
        assertThat(multipart.bodyParts[0].bodyText()).isEqualTo("Hello encrypted world")
        assertThat(multipart.bodyParts[1].bodyText()).isEqualTo("<p>Hello encrypted world</p>")
    }

    @Test
    fun `decrypt() without key alias should not modify message`() {
        val message = createEncryptedMessage(key)

        testSubject.decrypt(message, null)

        assertThat(message.mimeType).isEqualTo("application/pkcs7-mime")
    }

    @Test
    fun `decrypt() with message encrypted for another key should not modify message`() {
        val message = createEncryptedMessage(otherKey)

        testSubject.decrypt(message, KEY_ALIAS)

        assertThat(message.mimeType).isEqualTo("application/pkcs7-mime")
    }

    @Test
    fun `decrypt() with unencrypted message should not modify message`() {
        val message = parse(
            """
            From: alice@example.com
            Subject: Plain
            Content-Type: text/plain

            Plain text
            """.trimIndent(),
        )

        testSubject.decrypt(message, KEY_ALIAS)

        assertThat(message.mimeType).isEqualTo("text/plain")
        assertThat(message.bodyText()).startsWith("Plain text")
    }

    private fun createEncryptedMessage(recipientKey: SmimeKey): Message {
        return parse(SmimeTestData.createEncryptedMessageText(recipientKey))
    }

    private fun parse(text: String): Message {
        return MimeMessage.parseMimeMessage(text.replace(Regex("\r?\n"), "\r\n").byteInputStream(), true)
    }

    private fun com.fsck.k9.mail.Part.bodyText(): String {
        return MimeUtility.decodeBody(body).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private companion object {
        const val KEY_ALIAS = "alias"
    }
}
