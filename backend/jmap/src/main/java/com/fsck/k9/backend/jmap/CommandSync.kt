package com.fsck.k9.backend.jmap

import com.fsck.k9.backend.api.BackendFolder
import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.backend.api.SyncConfig
import com.fsck.k9.backend.api.SyncListener
import com.fsck.k9.mail.AuthenticationFailedException
import net.thunderbird.components.core.logging.Logger
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.client.JmapRequest
import rs.ltt.jmap.client.api.MethodErrorResponseException
import rs.ltt.jmap.client.api.UnauthorizedException
import rs.ltt.jmap.common.Request.Invocation.ResultReference
import rs.ltt.jmap.common.entity.Comparator
import rs.ltt.jmap.common.entity.Email
import rs.ltt.jmap.common.entity.filter.EmailFilterCondition
import rs.ltt.jmap.common.entity.query.EmailQuery
import rs.ltt.jmap.common.method.call.email.ChangesEmailMethodCall
import rs.ltt.jmap.common.method.call.email.GetEmailMethodCall
import rs.ltt.jmap.common.method.call.email.QueryChangesEmailMethodCall
import rs.ltt.jmap.common.method.call.email.QueryEmailMethodCall
import rs.ltt.jmap.common.method.response.email.ChangesEmailMethodResponse
import rs.ltt.jmap.common.method.response.email.GetEmailMethodResponse
import rs.ltt.jmap.common.method.response.email.QueryChangesEmailMethodResponse
import rs.ltt.jmap.common.method.response.email.QueryEmailMethodResponse

private const val TAG = "CommandSync"

internal class CommandSync(
    private val backendStorage: BackendStorage,
    private val jmapClient: JmapClient,
    private val commandDownloadMessage: CommandDownloadMessage,
    private val folderChangeTracker: FolderChangeTracker,
    private val accountId: String,
    private val logger: Logger,
) {

    fun sync(folderServerId: String, syncConfig: SyncConfig, listener: SyncListener) {
        var backendFolder: BackendFolder? = null
        try {
            backendFolder = backendStorage.getFolder(folderServerId)
            val changeMark = folderChangeTracker.getChangeMark(backendFolder)
            listener.syncStarted(folderServerId)

            val limit = if (backendFolder.visibleLimit > 0) backendFolder.visibleLimit.toLong() else null

            // The query state is only valid for the visible limit it was created with, e.g. "load more" needs a full
            // sync to fetch older messages.
            val queryLimit = backendFolder.getFolderExtraNumber(EXTRA_QUERY_LIMIT)
            val queryState = backendFolder.getFolderExtraString(EXTRA_QUERY_STATE)
                .takeIf { queryLimit == backendFolder.visibleLimit.toLong() }
            if (queryState == null) {
                fullSync(backendFolder, folderServerId, syncConfig, limit, listener)
            } else {
                deltaSync(backendFolder, folderServerId, syncConfig, limit, queryState, listener)
            }

            folderChangeTracker.clearChangeMark(backendFolder, changeMark)
            backendFolder.setLastChecked(System.currentTimeMillis())
            listener.syncFinished(folderServerId)
        } catch (e: UnauthorizedException) {
            logger.error(tag = TAG, throwable = e) { "Authentication failure during sync" }

            val exception = AuthenticationFailedException(e.message ?: "Authentication failed", e)
            listener.syncFailed(folderServerId, "Authentication failed", exception)
        } catch (e: Exception) {
            logger.error(tag = TAG, throwable = e) { "Unexpected failure during sync" }

            // Like IMAP, so a failing folder isn't retried too often. Change detection still reports it.
            try {
                backendFolder?.setLastChecked(System.currentTimeMillis())
            } catch (e: Exception) {
                logger.error(tag = TAG, throwable = e) { "Could not set last checked" }
            }
            listener.syncFailed(folderServerId, "Unexpected failure", e)
        }
    }

    private fun fullSync(
        backendFolder: BackendFolder,
        folderServerId: String,
        syncConfig: SyncConfig,
        limit: Long?,
        listener: SyncListener,
    ) {
        val cachedServerIds: Set<String> = backendFolder.getMessageServerIds()

        if (limit != null) {
            logger.debug(tag = TAG) { "Fetching $limit latest messages in ${backendFolder.name} ($folderServerId)" }
        } else {
            logger.debug(tag = TAG) { "Fetching all messages in ${backendFolder.name} ($folderServerId)" }
        }

        val queryEmailCall = jmapClient.call(
            QueryEmailMethodCall.builder()
                .accountId(accountId)
                .query(createEmailQuery(folderServerId))
                .limit(limit)
                .build(),
        )
        val queryEmailResponse = queryEmailCall.getMainResponseBlocking<QueryEmailMethodResponse>()
        val queryState = if (queryEmailResponse.isCanCalculateChanges) queryEmailResponse.queryState else null
        val remoteServerIds = queryEmailResponse.ids.toSet()

        // Fetch info for new messages and flags for cached ones at once. The state of the first response is the
        // starting point for later flag changes. With no remote messages, a zero-id request returns the state.
        val maxObjectsInGet = jmapClient.session.get().maxObjectsInGet
        val getEmailResponses = remoteServerIds
            .chunked(maxObjectsInGet)
            .ifEmpty { listOf(emptyList()) }
            .map { emailIdsChunk -> getEmailResponseFromServer(emailIdsChunk, CommandDownloadMessage.INFO_PROPERTIES) }
        val emailState = getEmailResponses.first().state

        val destroyServerIds = (cachedServerIds - remoteServerIds).toList()
        val (refreshEmails, newEmails) = getEmailResponses
            .flatMap { it.list.toList() }
            .partition { it.id in cachedServerIds }

        handleFolderUpdates(
            backendFolder = backendFolder,
            folderServerId = folderServerId,
            syncConfig = syncConfig,
            destroyServerIds = destroyServerIds,
            newEmails = newEmails,
            newQueryState = queryState,
            listener = listener,
        )

        refreshEmails.forEach { email ->
            syncFlagsForMessage(backendFolder, folderServerId, syncConfig, email, listener)
        }
        backendFolder.saveEmailState(emailState)
    }

    private fun createEmailQuery(folderServerId: String): EmailQuery {
        val filter = EmailFilterCondition.builder()
            .inMailbox(folderServerId)
            .build()

        return EmailQuery.of(filter, arrayOf(Comparator("receivedAt", false)))
    }

    @Suppress("LongMethod")
    private fun deltaSync(
        backendFolder: BackendFolder,
        folderServerId: String,
        syncConfig: SyncConfig,
        limit: Long?,
        queryState: String,
        listener: SyncListener,
    ) {
        logger.debug(tag = TAG) { "Updating messages in ${backendFolder.name} ($folderServerId)" }

        val maxObjectsInGet = jmapClient.session.get().maxObjectsInGet
        val emailState = backendFolder.getFolderExtraString(EXTRA_EMAIL_STATE)

        val multiCall = jmapClient.newMultiCall()
        val queryChangesEmailCall = multiCall.call(
            QueryChangesEmailMethodCall.builder()
                .accountId(accountId)
                .sinceQueryState(queryState)
                .query(createEmailQuery(folderServerId))
                .maxChanges(maxObjectsInGet.toLong())
                .build(),
        )
        val addedEmailsCall = multiCall.call(
            GetEmailMethodCall.builder()
                .accountId(accountId)
                .idsReference(queryChangesEmailCall.createResultReference(ResultReference.Path.ADDED_IDS))
                .properties(CommandDownloadMessage.INFO_PROPERTIES)
                .build(),
        )
        val emailChangesCall = emailState?.let { state ->
            multiCall.call(
                ChangesEmailMethodCall.builder()
                    .accountId(accountId)
                    .sinceState(state)
                    .build(),
            )
        }
        multiCall.execute()

        val queryChangesEmailResponse = try {
            queryChangesEmailCall.getMainResponseBlocking<QueryChangesEmailMethodResponse>()
        } catch (e: MethodErrorResponseException) {
            val errorType = e.methodErrorResponse.type
            if (errorType == ERROR_CANNOT_CALCULATE_CHANGES || errorType == ERROR_TOO_MANY_CHANGES) {
                logger.debug(tag = TAG) { "Server responded with '$errorType'; switching to full sync" }

                backendFolder.saveQueryState(null)
                fullSync(backendFolder, folderServerId, syncConfig, limit, listener)
                return
            }

            throw e
        }
        val addedEmailsResponse = addedEmailsCall.getMainResponseBlocking<GetEmailMethodResponse>()

        val cachedServerIds = backendFolder.getMessageServerIds()

        val removedServerIds = queryChangesEmailResponse.removed.toSet()
        val addedServerIds = queryChangesEmailResponse.added.map { it.item }.toSet()
        val newQueryState = queryChangesEmailResponse.newQueryState

        // An email can appear in both the 'removed' and the 'added' properties, e.g. when its position in the list
        // changes. But we don't want to remove a message from the database only to download it again right away.
        val retainedServerIds = removedServerIds.intersect(addedServerIds)
        val destroyServerIds = (removedServerIds - retainedServerIds).toList()
        val newServerIds = addedServerIds - retainedServerIds
        // Skip messages already present, e.g. saved by an earlier sync that failed before storing the query state.
        val newEmails = addedEmailsResponse.list.filter { it.id in newServerIds && it.id !in cachedServerIds }

        handleFolderUpdates(
            backendFolder = backendFolder,
            folderServerId = folderServerId,
            syncConfig = syncConfig,
            destroyServerIds = destroyServerIds,
            newEmails = newEmails,
            newQueryState = newQueryState,
            listener = listener,
        )

        // Includes the messages saved above, so their changes in later 'Email/changes' pages aren't dropped.
        val refreshServerIds = backendFolder.getMessageServerIds()
        val emailChanges = emailChangesCall?.let { getEmailChanges(it) }
        if (emailChanges == null) {
            refreshMessageFlags(backendFolder, folderServerId, syncConfig, refreshServerIds, listener)
            backendFolder.saveEmailState(addedEmailsResponse.state)
        } else {
            val destroyedServerIds = emailChanges.destroyed.intersect(refreshServerIds)
            destroyMessages(backendFolder, folderServerId, destroyedServerIds.toList(), listener)

            val updatedServerIds = emailChanges.updated.intersect(refreshServerIds) - destroyedServerIds
            refreshMessageFlags(backendFolder, folderServerId, syncConfig, updatedServerIds, listener)
            backendFolder.saveEmailState(emailChanges.newState)
        }
    }

    /**
     * Returns all Email changes since the state of [emailChangesCall], or `null` if the server can't calculate them.
     */
    private fun getEmailChanges(emailChangesCall: JmapRequest.Call): EmailChanges? {
        var response = try {
            emailChangesCall.getMainResponseBlocking<ChangesEmailMethodResponse>()
        } catch (e: MethodErrorResponseException) {
            if (e.methodErrorResponse.type == ERROR_CANNOT_CALCULATE_CHANGES) {
                logger.debug(tag = TAG) { "Can't calculate Email changes; refreshing flags of all messages" }
                return null
            }

            throw e
        }

        val updated = mutableSetOf<String>()
        val destroyed = mutableSetOf<String>()
        while (true) {
            updated += response.updated.orEmpty()
            destroyed += response.destroyed.orEmpty()
            if (!response.isHasMoreChanges) break

            response = jmapClient.call(
                ChangesEmailMethodCall.builder()
                    .accountId(accountId)
                    .sinceState(response.newState)
                    .build(),
            ).getMainResponseBlocking<ChangesEmailMethodResponse>()
        }

        return EmailChanges(updated, destroyed, response.newState)
    }

    private fun handleFolderUpdates(
        backendFolder: BackendFolder,
        folderServerId: String,
        syncConfig: SyncConfig,
        destroyServerIds: List<String>,
        newEmails: List<Email>,
        newQueryState: String?,
        listener: SyncListener,
    ) {
        destroyMessages(backendFolder, folderServerId, destroyServerIds, listener)

        if (newEmails.isEmpty()) {
            logger.debug(tag = TAG) { "No new messages on server" }
            backendFolder.saveQueryState(newQueryState)
            return
        }

        logger.debug(tag = TAG) { "New messages on server: ${newEmails.map { it.id }}" }
        // Like IMAP's highest known UID: messages not newer than any message seen before (e.g. older messages
        // fetched by "load more") are reported as old messages.
        val highestKnownReceivedAt = backendFolder.getFolderExtraNumber(EXTRA_HIGHEST_KNOWN_RECEIVED_AT) ?: 0
        var newHighestKnownReceivedAt = highestKnownReceivedAt
        var completed = 0
        var allSaved = true
        val total = newEmails.size
        commandDownloadMessage.saveMessages(backendFolder, syncConfig, newEmails) { email, saved ->
            listener.syncProgress(folderServerId, ++completed, total)
            allSaved = allSaved && saved
            if (saved) {
                val receivedAt = email.receivedAt.time
                newHighestKnownReceivedAt = maxOf(newHighestKnownReceivedAt, receivedAt)
                listener.syncNewMessage(folderServerId, email.id, isOldMessage = receivedAt <= highestKnownReceivedAt)
            }
        }

        backendFolder.setFolderExtraNumber(EXTRA_HIGHEST_KNOWN_RECEIVED_AT, newHighestKnownReceivedAt)
        // Without the query state the next sync is a full sync, which only fetches the missing messages.
        backendFolder.saveQueryState(if (allSaved) newQueryState else null)
    }

    private fun destroyMessages(
        backendFolder: BackendFolder,
        folderServerId: String,
        messageServerIds: List<String>,
        listener: SyncListener,
    ) {
        if (messageServerIds.isEmpty()) return

        logger.debug(tag = TAG) { "Removing messages no longer on server: $messageServerIds" }
        backendFolder.destroyMessages(messageServerIds)
        for (messageServerId in messageServerIds) {
            listener.syncRemovedMessage(folderServerId, messageServerId)
        }
    }

    private fun getEmailResponseFromServer(
        emailIdsChunk: List<String>,
        properties: Array<String>,
    ): GetEmailMethodResponse {
        val getEmailCall = jmapClient.call(
            GetEmailMethodCall.builder()
                .accountId(accountId)
                .ids(emailIdsChunk.toTypedArray())
                .properties(properties)
                .build(),
        )

        return getEmailCall.getMainResponseBlocking<GetEmailMethodResponse>()
    }

    private fun refreshMessageFlags(
        backendFolder: BackendFolder,
        folderServerId: String,
        syncConfig: SyncConfig,
        emailIds: Set<String>,
        listener: SyncListener,
    ) {
        if (emailIds.isEmpty()) return

        logger.verbose(tag = TAG) { "Fetching flags for messages: $emailIds" }

        val session = jmapClient.session.get()
        val maxObjectsInGet = session.maxObjectsInGet

        emailIds
            .asSequence()
            .chunked(maxObjectsInGet) { emailIdsChunk ->
                getEmailResponseFromServer(emailIdsChunk, FLAG_PROPERTIES).list.toList()
            }
            .flatten()
            .forEach { email ->
                syncFlagsForMessage(backendFolder, folderServerId, syncConfig, email, listener)
            }
    }

    private fun syncFlagsForMessage(
        backendFolder: BackendFolder,
        folderServerId: String,
        syncConfig: SyncConfig,
        email: Email,
        listener: SyncListener,
    ) {
        val messageServerId = email.id
        val localFlags = backendFolder.getMessageFlags(messageServerId)
        val remoteFlags = email.keywords.toFlags()
        var messageChanged = false
        for (flag in syncConfig.syncFlags) {
            val flagSetOnServer = flag in remoteFlags
            val flagSetLocally = flag in localFlags
            if (flagSetOnServer != flagSetLocally) {
                backendFolder.setMessageFlag(messageServerId, flag, flagSetOnServer)
                messageChanged = true
            }
        }

        if (messageChanged) {
            listener.syncFlagChanged(folderServerId, messageServerId)
        }
    }

    private fun BackendFolder.saveQueryState(queryState: String?) {
        setFolderExtraString(name = EXTRA_QUERY_STATE, value = queryState)
        setFolderExtraNumber(name = EXTRA_QUERY_LIMIT, value = visibleLimit.toLong())
    }

    private fun BackendFolder.saveEmailState(emailState: String?) {
        setFolderExtraString(name = EXTRA_EMAIL_STATE, value = emailState)
    }

    companion object {
        fun hasQueryState(backendFolder: BackendFolder): Boolean {
            return backendFolder.getFolderExtraString(EXTRA_QUERY_STATE) != null
        }

        private const val EXTRA_QUERY_STATE = "jmapQueryState"
        private const val EXTRA_EMAIL_STATE = "jmapEmailState"
        private const val EXTRA_QUERY_LIMIT = "jmapQueryLimit"
        private const val EXTRA_HIGHEST_KNOWN_RECEIVED_AT = "jmapHighestKnownReceivedAt"
        private const val ERROR_CANNOT_CALCULATE_CHANGES = "cannotCalculateChanges"
        private const val ERROR_TOO_MANY_CHANGES = "tooManyChanges"
        private val FLAG_PROPERTIES = arrayOf("id", "keywords")
    }
}

private class EmailChanges(
    val updated: Set<String>,
    val destroyed: Set<String>,
    val newState: String,
)
