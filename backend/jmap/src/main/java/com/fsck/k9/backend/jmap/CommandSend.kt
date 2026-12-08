package com.fsck.k9.backend.jmap

import com.fsck.k9.mail.Message
import com.fsck.k9.mail.Message.RecipientType
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.common.exception.MessagingException
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.common.entity.Address
import rs.ltt.jmap.common.entity.EmailImport
import rs.ltt.jmap.common.entity.EmailSubmission
import rs.ltt.jmap.common.entity.Envelope
import rs.ltt.jmap.common.entity.Role
import rs.ltt.jmap.common.method.call.identity.GetIdentityMethodCall
import rs.ltt.jmap.common.method.call.mailbox.GetMailboxMethodCall
import rs.ltt.jmap.common.method.call.submission.SetEmailSubmissionMethodCall
import rs.ltt.jmap.common.method.response.email.ImportEmailMethodResponse
import rs.ltt.jmap.common.method.response.identity.GetIdentityMethodResponse
import rs.ltt.jmap.common.method.response.mailbox.GetMailboxMethodResponse
import rs.ltt.jmap.common.method.response.submission.SetEmailSubmissionMethodResponse

private const val TAG = "CommandSend"

class CommandSend(
    private val jmapClient: JmapClient,
    private val commandUpload: CommandUpload,
    private val accountId: String,
    private val logger: Logger,
) {
    fun sendMessage(message: Message) {
        val recipients = listOf(RecipientType.TO, RecipientType.CC, RecipientType.BCC)
            .flatMap { message.getRecipients(it).toList() }
            .map { it.address }
            .distinct()
        val fromAddress = message.from.firstOrNull()?.address
        if (recipients.isEmpty() || fromAddress == null) {
            throw MessagingException("Message needs at least one recipient and a From address")
        }

        val blob = commandUpload.uploadMessageAsBlob(message)
        val mailboxId = findMailboxForSentMessage()
        val identityId = findIdentityId(fromAddress)

        val importResponse = jmapClient.call(
            rs.ltt.jmap.common.method.call.email.ImportEmailMethodCall.builder()
                .accountId(accountId)
                .email(
                    EMAIL_ID,
                    EmailImport.builder()
                        .blobId(blob.blobId)
                        .keywords(mapOf("\$seen" to true))
                        .mailboxIds(mapOf(mailboxId to true))
                        .build(),
                )
                .build(),
        ).getMainResponseBlocking<ImportEmailMethodResponse>()
        val emailId = importResponse.created?.get(EMAIL_ID)?.id
            ?: throw MessagingException("Importing message failed: ${importResponse.notCreated?.get(EMAIL_ID)}")

        submit(emailId, identityId, fromAddress, recipients)
    }

    private fun submit(emailId: String, identityId: String, fromAddress: String, recipients: List<String>) {
        val envelope = Envelope.builder()
            .mailFrom(Address.builder().email(fromAddress).build())
            .rcptTo(recipients.map { Address.builder().email(it).build() })
            .build()

        val submissionResponse = jmapClient.call(
            SetEmailSubmissionMethodCall.builder()
                .accountId(accountId)
                .create(
                    mapOf(
                        SUBMISSION_ID to EmailSubmission.builder()
                            .identityId(identityId)
                            .emailId(emailId)
                            .envelope(envelope)
                            .build(),
                    ),
                )
                .onSuccessDestroyEmail(listOf("#$SUBMISSION_ID"))
                .build(),
        ).getMainResponseBlocking<SetEmailSubmissionMethodResponse>()

        if (submissionResponse.created?.containsKey(SUBMISSION_ID) != true) {
            val error = submissionResponse.notCreated?.get(SUBMISSION_ID)
            logger.warn(tag = TAG) { "Email submission failed: ${error?.type}" }
            throw MessagingException("Sending message failed: ${error?.type} ${error?.description}")
        }
    }

    // The imported message is only needed for submission and destroyed afterwards. The app uploads the copy for the
    // Sent folder itself, so importing into Sent would create a duplicate.
    private fun findMailboxForSentMessage(): String {
        val mailboxes = jmapClient.call(GetMailboxMethodCall.builder().accountId(accountId).build())
            .getMainResponseBlocking<GetMailboxMethodResponse>().list.toList()
        return (
            mailboxes.firstOrNull { it.role == Role.DRAFTS }
                ?: mailboxes.firstOrNull { it.role == Role.SENT }
                ?: mailboxes.firstOrNull { it.role == Role.INBOX }
                ?: mailboxes.firstOrNull()
            )?.id ?: throw MessagingException("No mailbox found")
    }

    private fun findIdentityId(fromAddress: String): String {
        val identities = jmapClient.call(GetIdentityMethodCall.builder().accountId(accountId).build())
            .getMainResponseBlocking<GetIdentityMethodResponse>().list.toList()
        return (identities.firstOrNull { it.email.equals(fromAddress, ignoreCase = true) } ?: identities.firstOrNull())
            ?.id ?: throw MessagingException("No JMAP identity found")
    }

    companion object {
        private const val EMAIL_ID = "s1"
        private const val SUBMISSION_ID = "sub1"
    }
}
