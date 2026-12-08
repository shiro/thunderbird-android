package com.fsck.k9.backend.jmap

import com.fsck.k9.backend.api.BackendFolder
import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.backend.api.SyncConfig
import com.fsck.k9.mail.BodyFactory
import com.fsck.k9.mail.MessageDownloadState
import com.fsck.k9.mail.Part
import com.fsck.k9.mail.internet.MimeBodyPart
import com.fsck.k9.mail.internet.MimeHeader
import com.fsck.k9.mail.internet.MimeMessage
import com.fsck.k9.mail.internet.MimeMessageHelper
import com.fsck.k9.mail.internet.MimeMultipart
import com.fsck.k9.mail.internet.MimeUtility
import com.fsck.k9.mail.internet.TextBody
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.core.common.mail.Flag
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.client.http.HttpAuthentication
import rs.ltt.jmap.common.entity.Email
import rs.ltt.jmap.common.entity.EmailBodyPart
import rs.ltt.jmap.common.entity.EmailBodyValue
import rs.ltt.jmap.common.entity.EmailHeader
import rs.ltt.jmap.common.method.call.email.GetEmailMethodCall
import rs.ltt.jmap.common.method.response.email.GetEmailMethodResponse

private const val TAG = "CommandDownloadMessage"
private const val ENCODING_8BIT = "8bit"

/**
 * Downloads messages in full, or, if they exceed [SyncConfig.maximumAutoDownloadMessageSize], only their structure
 * and text parts. Missing parts are fetched on demand by [fetchPart] or [downloadCompleteMessage].
 */
internal class CommandDownloadMessage(
    private val backendStorage: BackendStorage,
    private val jmapClient: JmapClient,
    private val okHttpClient: OkHttpClient,
    private val accountId: String,
    private val httpAuthentication: HttpAuthentication,
    private val logger: Logger,
) {
    fun downloadMessage(syncConfig: SyncConfig, folderServerId: String, messageServerId: String) {
        val email = getEmail(messageServerId, INFO_PROPERTIES)
        saveMessages(backendStorage.getFolder(folderServerId), syncConfig, listOf(email)) { _, _ -> }
    }

    fun downloadMessageStructure(folderServerId: String, messageServerId: String) {
        val email = getEmail(messageServerId, STRUCTURE_PROPERTIES, BODY_PROPERTIES)
        val message = email.toMessage(bodyValues = emptyMap())
        runBlocking { backendStorage.getFolder(folderServerId).saveMessage(message, MessageDownloadState.ENVELOPE) }
    }

    fun downloadCompleteMessage(folderServerId: String, messageServerId: String) {
        val email = getEmail(messageServerId, INFO_PROPERTIES)
        if (!saveFullMessage(backendStorage.getFolder(folderServerId), email)) {
            throw MessagingException("Failed to download message")
        }
    }

    fun fetchPart(part: Part, bodyFactory: BodyFactory) {
        val blobId = part.serverExtra ?: throw MessagingException("Missing blob ID")
        downloadBlob(blobId) { response ->
            if (!response.isSuccessful) throw MessagingException("Failed to download part: ${response.code}")

            val body = bodyFactory.createBody(ENCODING_8BIT, part.contentType, response.body.byteStream())
            part.body = body
        }
    }

    /**
     * Saves new messages, reporting each processed email and whether it was saved to [onMessageProcessed].
     *
     * @param emails Emails with at least [INFO_PROPERTIES].
     */
    fun saveMessages(
        backendFolder: BackendFolder,
        syncConfig: SyncConfig,
        emails: List<Email>,
        onMessageProcessed: (email: Email, saved: Boolean) -> Unit,
    ) {
        val maxDownloadSize = syncConfig.maximumAutoDownloadMessageSize
        val (largeEmails, smallEmails) = emails.partition { maxDownloadSize > 0 && it.size > maxDownloadSize }
        for (email in smallEmails) {
            val saved = saveFullMessage(backendFolder, email)
            if (!saved) {
                logger.debug(tag = TAG) { "Failed to download message: ${email.id}" }
            }
            onMessageProcessed(email, saved)
        }

        if (largeEmails.isEmpty()) return

        val maxObjectsInGet = jmapClient.session.get().maxObjectsInGet
        for (chunk in largeEmails.chunked(maxObjectsInGet)) {
            for (email in getPartialEmails(chunk.map { it.id }, maxDownloadSize)) {
                val message = email.toMessage(email.bodyValues.orEmpty())
                runBlocking { backendFolder.saveMessage(message, MessageDownloadState.PARTIAL) }
                onMessageProcessed(email, true)
            }
        }
    }

    private fun saveFullMessage(backendFolder: BackendFolder, email: Email): Boolean {
        logger.verbose(tag = TAG) { "Downloading message ${email.id}" }
        val message = downloadBlob(email.blobId) { response ->
            if (response.isSuccessful) MimeMessage.parseMimeMessage(response.body.byteStream(), false, logger) else null
        } ?: return false

        message.setMetadata(email)
        runBlocking { backendFolder.saveMessage(message, MessageDownloadState.FULL) }
        return true
    }

    private fun <T> downloadBlob(blobId: String, block: (Response) -> T): T {
        val session = jmapClient.session.get()
        val downloadUrl = session.getDownloadUrl(accountId, blobId, blobId, "application/octet-stream")
        val request = Request.Builder()
            .url(downloadUrl)
            .apply {
                httpAuthentication.authenticate(this)
            }
            .build()

        return okHttpClient.newCall(request).execute().use(block)
    }

    private fun getEmail(
        messageServerId: String,
        properties: Array<String>,
        bodyProperties: Array<String>? = null,
    ): Email {
        val getEmailCall = jmapClient.call(
            GetEmailMethodCall.builder()
                .accountId(accountId)
                .ids(arrayOf(messageServerId))
                .properties(properties)
                .bodyProperties(bodyProperties)
                .build(),
        )

        return getEmailCall.getMainResponseBlocking<GetEmailMethodResponse>().list.firstOrNull()
            ?: throw MessagingException("Message not found")
    }

    private fun getPartialEmails(emailIds: List<String>, maxBodyValueBytes: Int): List<Email> {
        val getEmailCall = jmapClient.call(
            GetEmailMethodCall.builder()
                .accountId(accountId)
                .ids(emailIds.toTypedArray())
                .properties(STRUCTURE_PROPERTIES + "bodyValues")
                .bodyProperties(BODY_PROPERTIES)
                .fetchTextBodyValues(true)
                .fetchHTMLBodyValues(true)
                .maxBodyValueBytes(maxBodyValueBytes.toLong())
                .build(),
        )

        return getEmailCall.getMainResponseBlocking<GetEmailMethodResponse>().list.toList()
    }

    companion object {
        val INFO_PROPERTIES = arrayOf("id", "blobId", "size", "receivedAt", "keywords")
        private val STRUCTURE_PROPERTIES = INFO_PROPERTIES + arrayOf("headers", "bodyStructure")
        private val BODY_PROPERTIES = arrayOf("partId", "blobId", "size", "headers", "type", "subParts")
    }
}

/**
 * Builds a message from its headers and body structure. Text parts with a body value get that text, all other
 * leaf parts are left empty with their blob ID as server extra, so they can be fetched by
 * [CommandDownloadMessage.fetchPart].
 */
private fun Email.toMessage(bodyValues: Map<String, EmailBodyValue>): MimeMessage {
    val email = this
    return MimeMessage().apply {
        addRawHeaders(email.headers)
        email.bodyStructure?.let { setBody(it, bodyValues) }
        setMetadata(email)
    }
}

private fun Part.setBody(bodyPart: EmailBodyPart, bodyValues: Map<String, EmailBodyValue>) {
    val subParts = bodyPart.subParts
    if (MimeUtility.isMultipart(bodyPart.type) && subParts != null) {
        val boundary = MimeUtility.getHeaderParameter(contentType, "boundary")
        val multipart = boundary?.let { MimeMultipart(bodyPart.type, it) } ?: MimeMultipart.newInstance()
        for (subPart in subParts) {
            val mimeBodyPart = MimeBodyPart().apply {
                addRawHeaders(subPart.headers)
                setBody(subPart, bodyValues)
            }
            multipart.addBodyPart(mimeBodyPart)
        }
        MimeMessageHelper.setBody(this, multipart)
        return
    }

    val bodyValue = bodyPart.partId?.let { bodyValues[it] }
    if (bodyValue != null) {
        MimeMessageHelper.setBody(this, TextBody(bodyValue.value))
    } else {
        // Like IMAP, add the size so it can be displayed before the part is downloaded. Blobs are downloaded
        // without transfer encoding.
        val contentDisposition = getHeader(MimeHeader.HEADER_CONTENT_DISPOSITION).firstOrNull().orEmpty()
        if (bodyPart.size != null && MimeUtility.getHeaderParameter(contentDisposition, "size") == null) {
            setHeader(MimeHeader.HEADER_CONTENT_DISPOSITION, "$contentDisposition;\r\n size=${bodyPart.size}")
        }
        setHeader(MimeHeader.HEADER_CONTENT_TRANSFER_ENCODING, ENCODING_8BIT)
        serverExtra = bodyPart.blobId
    }
}

private fun Part.addRawHeaders(headers: List<EmailHeader>?) {
    headers?.forEach { header -> addRawHeader(header.name, "${header.name}:${header.value}") }
}

private fun MimeMessage.setMetadata(email: Email) {
    uid = email.id
    setInternalSentDate(email.receivedAt)
    setFlags(email.keywords.toFlags(), true)
}

internal fun Map<String, Boolean>?.toFlags(): Set<Flag> {
    return if (this == null) {
        emptySet()
    } else {
        filterValues { it }.keys
            .mapNotNull { keyword -> keyword.toFlag() }
            .toSet()
    }
}

private fun String.toFlag(): Flag? = when (this) {
    "\$seen" -> Flag.SEEN
    "\$flagged" -> Flag.FLAGGED
    "\$draft" -> Flag.DRAFT
    "\$answered" -> Flag.ANSWERED
    "\$forwarded" -> Flag.FORWARDED
    else -> null
}
