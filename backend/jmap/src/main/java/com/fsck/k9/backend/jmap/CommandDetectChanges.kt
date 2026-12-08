package com.fsck.k9.backend.jmap

import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.backend.api.FolderChanges
import net.thunderbird.components.core.logging.Logger
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.client.JmapRequest
import rs.ltt.jmap.client.api.MethodErrorResponseException
import rs.ltt.jmap.common.Request.Invocation.ResultReference
import rs.ltt.jmap.common.method.MethodResponse
import rs.ltt.jmap.common.method.call.email.ChangesEmailMethodCall
import rs.ltt.jmap.common.method.call.email.GetEmailMethodCall
import rs.ltt.jmap.common.method.call.mailbox.ChangesMailboxMethodCall
import rs.ltt.jmap.common.method.call.mailbox.GetMailboxMethodCall
import rs.ltt.jmap.common.method.response.email.ChangesEmailMethodResponse
import rs.ltt.jmap.common.method.response.email.GetEmailMethodResponse
import rs.ltt.jmap.common.method.response.mailbox.ChangesMailboxMethodResponse
import rs.ltt.jmap.common.method.response.mailbox.GetMailboxMethodResponse

private const val TAG = "CommandDetectChanges"

/**
 * Finds the folders affected by changes since the last check with one request: `Email/changes` plus the
 * `mailboxIds` of created and updated emails, and `Mailbox/changes`.
 *
 * Mailboxes whose counts changed are included, which covers emails moved out of a mailbox. Destroyed emails have no
 * mailbox information, so all folders are marked. Changed folders are recorded in [FolderChangeTracker] before the
 * states are saved, so they're returned until synced successfully.
 */
internal class CommandDetectChanges(
    private val backendStorage: BackendStorage,
    private val jmapClient: JmapClient,
    private val folderChangeTracker: FolderChangeTracker,
    private val accountId: String,
    private val logger: Logger,
) {
    private val lock = Any()

    fun detectChangedFolders(): FolderChanges = synchronized(lock) {
        val emailState = backendStorage.getExtraString(EXTRA_EMAIL_STATE)
        val mailboxState = backendStorage.getExtraString(EXTRA_MAILBOX_STATE)
        val changes = if (emailState != null && mailboxState != null) {
            fetchChanges(emailState, mailboxState)
        } else {
            null
        }

        if (changes == null) {
            logger.debug(tag = TAG) { "No usable state; all folders need to be synced" }
            val (newEmailState, newMailboxState) = fetchStates()
            folderChangeTracker.markChanged(backendStorage.getFolderServerIds())
            saveStates(newEmailState, newMailboxState)
            return FolderChanges(folderChangeTracker.getChangedFolders(), folderListChanged = true)
        }

        val localFolderServerIds = backendStorage.getFolderServerIds()
        val markedFolderServerIds = changes.folderServerIds?.let { localFolderServerIds.intersect(it) }
        folderChangeTracker.markChanged(markedFolderServerIds ?: localFolderServerIds)
        saveStates(changes.emailState, changes.mailboxState)

        // Includes changed folders not known locally yet, e.g. a new folder that receives mail.
        val folderServerIds = folderChangeTracker.getChangedFolders() + changes.folderServerIds.orEmpty()
        logger.debug(tag = TAG) { "Changed folders: ${folderServerIds.size}" }
        return FolderChanges(folderServerIds, changes.folderListChanged)
    }

    /**
     * Returns `null` if the server can't calculate the changes.
     */
    private fun fetchChanges(emailState: String, mailboxState: String): Changes? {
        val maxChanges = jmapClient.session.get().maxObjectsInGet.toLong()

        val multiCall = jmapClient.newMultiCall()
        val emailChangesCall = multiCall.call(
            ChangesEmailMethodCall.builder()
                .accountId(accountId)
                .sinceState(emailState)
                .maxChanges(maxChanges)
                .build(),
        )
        val createdEmailsCall = multiCall.getMailboxIdsCall(emailChangesCall, ResultReference.Path.CREATED)
        val updatedEmailsCall = multiCall.getMailboxIdsCall(emailChangesCall, ResultReference.Path.UPDATED)
        val mailboxChangesCall = multiCall.call(
            ChangesMailboxMethodCall.builder()
                .accountId(accountId)
                .sinceState(mailboxState)
                .build(),
        )
        multiCall.execute()

        val emailChanges = getChangesResponse<ChangesEmailMethodResponse>(emailChangesCall)
        val mailboxChanges = getChangesResponse<ChangesMailboxMethodResponse>(mailboxChangesCall)
        if (emailChanges == null || mailboxChanges == null) return null

        val updatedMailboxes = mailboxChanges.updated.orEmpty().toSet()
        val onlyCountsUpdated = mailboxChanges.updatedProperties?.all { it in COUNT_PROPERTIES } == true
        val folderListChanged = mailboxChanges.isHasMoreChanges ||
            !mailboxChanges.created.isNullOrEmpty() ||
            !mailboxChanges.destroyed.isNullOrEmpty() ||
            (updatedMailboxes.isNotEmpty() && !onlyCountsUpdated)

        val allFolders = emailChanges.isHasMoreChanges ||
            mailboxChanges.isHasMoreChanges ||
            !emailChanges.destroyed.isNullOrEmpty()
        val folderServerIds = if (allFolders) {
            null
        } else {
            val emails = createdEmailsCall.getMainResponseBlocking<GetEmailMethodResponse>().list +
                updatedEmailsCall.getMainResponseBlocking<GetEmailMethodResponse>().list
            emails.flatMapTo(updatedMailboxes.toMutableSet()) { it.mailboxIds.orEmpty().keys }
        }

        return Changes(folderServerIds, folderListChanged, emailChanges.newState, mailboxChanges.newState)
    }

    private fun JmapClient.MultiCall.getMailboxIdsCall(changesCall: JmapRequest.Call, path: String): JmapRequest.Call {
        return call(
            GetEmailMethodCall.builder()
                .accountId(accountId)
                .idsReference(changesCall.createResultReference(path))
                .properties(MAILBOX_IDS_PROPERTIES)
                .build(),
        )
    }

    private inline fun <reified T : MethodResponse> getChangesResponse(
        call: JmapRequest.Call,
    ): T? {
        return try {
            call.getMainResponseBlocking<T>()
        } catch (e: MethodErrorResponseException) {
            if (e.methodErrorResponse.type != ERROR_CANNOT_CALCULATE_CHANGES) throw e
            logger.debug(tag = TAG) { "Server can't calculate changes" }
            null
        }
    }

    private fun fetchStates(): Pair<String, String> {
        val multiCall = jmapClient.newMultiCall()
        val emailCall = multiCall.call(
            GetEmailMethodCall.builder().accountId(accountId).ids(emptyArray()).properties(ID_PROPERTIES).build(),
        )
        val mailboxCall = multiCall.call(
            GetMailboxMethodCall.builder().accountId(accountId).ids(emptyArray()).properties(ID_PROPERTIES).build(),
        )
        multiCall.execute()

        return emailCall.getMainResponseBlocking<GetEmailMethodResponse>().state to
            mailboxCall.getMainResponseBlocking<GetMailboxMethodResponse>().state
    }

    private fun saveStates(emailState: String, mailboxState: String) {
        backendStorage.setExtraString(EXTRA_EMAIL_STATE, emailState)
        backendStorage.setExtraString(EXTRA_MAILBOX_STATE, mailboxState)
    }

    /**
     * @param folderServerIds The changed folders, or `null` if any folder may have changed.
     */
    private class Changes(
        val folderServerIds: Set<String>?,
        val folderListChanged: Boolean,
        val emailState: String,
        val mailboxState: String,
    )

    private companion object {
        const val EXTRA_EMAIL_STATE = "jmapChangesEmailState"
        const val EXTRA_MAILBOX_STATE = "jmapChangesMailboxState"
        const val ERROR_CANNOT_CALCULATE_CHANGES = "cannotCalculateChanges"
        val MAILBOX_IDS_PROPERTIES = arrayOf("id", "mailboxIds")
        val ID_PROPERTIES = arrayOf("id")
        val COUNT_PROPERTIES = setOf("totalEmails", "unreadEmails", "totalThreads", "unreadThreads")
    }
}
