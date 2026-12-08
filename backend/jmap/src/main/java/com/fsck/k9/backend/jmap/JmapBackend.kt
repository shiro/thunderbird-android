package com.fsck.k9.backend.jmap

import com.fsck.k9.backend.api.Backend
import com.fsck.k9.backend.api.BackendAlarmScheduler
import com.fsck.k9.backend.api.BackendPusher
import com.fsck.k9.backend.api.BackendPusherCallback
import com.fsck.k9.backend.api.BackendStorage
import com.fsck.k9.backend.api.FolderChanges
import com.fsck.k9.backend.api.PushSubscriptionKeys
import com.fsck.k9.backend.api.PushVerification
import com.fsck.k9.backend.api.SyncConfig
import com.fsck.k9.backend.api.SyncListener
import com.fsck.k9.mail.BodyFactory
import com.fsck.k9.mail.Message
import com.fsck.k9.mail.Part
import com.fsck.k9.mail.power.PowerManager
import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.common.exception.MessagingException
import net.thunderbird.core.common.mail.Flag
import net.thunderbird.feature.mail.folder.api.FolderPathDelimiter
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.client.http.BasicAuthHttpAuthentication
import rs.ltt.jmap.client.http.HttpAuthentication
import rs.ltt.jmap.common.entity.capability.MailAccountCapability

class JmapBackend(
    /** The app's account ID (not the JMAP account ID), used to name wake locks. */
    private val localAccountId: String,
    backendStorage: BackendStorage,
    private val okHttpClient: OkHttpClient,
    private val config: JmapConfig,
    private val powerManager: PowerManager,
    private val alarmScheduler: BackendAlarmScheduler,
    private val logger: Logger,
) : Backend {
    private val httpAuthentication = config.toHttpAuthentication()
    private val jmapClient = createJmapClient(config, httpAuthentication)
    private val accountId: String by lazy {
        config.accountId ?: resolveAccountId()
    }
    private val commandRefreshFolderList by lazy {
        CommandRefreshFolderList(backendStorage, jmapClient, accountId, config.isSubscribedFoldersOnly)
    }
    private val commandDownloadMessage by lazy {
        CommandDownloadMessage(backendStorage, jmapClient, okHttpClient, accountId, httpAuthentication, logger)
    }
    private val folderChangeTracker = FolderChangeTracker(backendStorage)
    private val commandSync by lazy {
        CommandSync(backendStorage, jmapClient, commandDownloadMessage, folderChangeTracker, accountId, logger)
    }
    private val commandDetectChanges by lazy {
        CommandDetectChanges(backendStorage, jmapClient, folderChangeTracker, accountId, logger)
    }
    private val commandSetFlag by lazy { CommandSetFlag(jmapClient, accountId, logger) }
    private val commandDelete by lazy { CommandDelete(jmapClient, accountId, logger) }
    private val commandMove by lazy { CommandMove(jmapClient, accountId, logger) }
    private val commandUpload by lazy { CommandUpload(jmapClient, okHttpClient, httpAuthentication, accountId, logger) }
    private val commandSend by lazy { CommandSend(jmapClient, commandUpload, accountId, logger) }
    private val commandSearch by lazy { CommandSearch(jmapClient, accountId, logger) }
    private val commandFolderManagement by lazy { CommandFolderManagement(jmapClient, accountId, logger) }
    private val commandPushSubscription by lazy {
        CommandPushSubscription(jmapClient, okHttpClient, httpAuthentication, logger)
    }
    override val supportsFlags = true
    override val supportsExpunge = false
    override val supportsMove = true
    override val supportsCopy = true
    override val supportsUpload = true
    override val supportsTrashFolder = true
    override val supportsSearchByDate = true
    override val supportsFolderSubscriptions = true
    override val isPushCapable = true
    override val supportsFolderManagement = true

    override fun refreshFolderList(): FolderPathDelimiter? {
        return commandRefreshFolderList.refreshFolderList()
    }

    override fun sync(folderServerId: String, syncConfig: SyncConfig, listener: SyncListener) {
        commandSync.sync(folderServerId, syncConfig, listener)
    }

    override fun downloadMessage(syncConfig: SyncConfig, folderServerId: String, messageServerId: String) {
        commandDownloadMessage.downloadMessage(syncConfig, folderServerId, messageServerId)
    }

    override fun downloadMessageStructure(folderServerId: String, messageServerId: String) {
        commandDownloadMessage.downloadMessageStructure(folderServerId, messageServerId)
    }

    override suspend fun downloadCompleteMessage(folderServerId: String, messageServerId: String) {
        commandDownloadMessage.downloadCompleteMessage(folderServerId, messageServerId)
    }

    override fun setFlag(folderServerId: String, messageServerIds: List<String>, flag: Flag, newState: Boolean) {
        commandSetFlag.setFlag(messageServerIds, flag, newState)
    }

    override fun markAllAsRead(folderServerId: String) {
        commandSetFlag.markAllAsRead(folderServerId)
    }

    override fun expunge(folderServerId: String) {
        // Not needed for JMAP
    }

    override fun deleteMessages(folderServerId: String, messageServerIds: List<String>) {
        commandDelete.deleteMessages(messageServerIds)
    }

    override fun deleteAllMessages(folderServerId: String) {
        commandDelete.deleteAllMessages(folderServerId)
    }

    override fun moveMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>? {
        commandMove.moveMessages(targetFolderServerId, messageServerIds)
        return messageServerIds.associateWith { it }
    }

    override fun moveMessagesAndMarkAsRead(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>? {
        commandMove.moveMessagesAndMarkAsRead(targetFolderServerId, messageServerIds)
        return messageServerIds.associateWith { it }
    }

    override fun copyMessages(
        sourceFolderServerId: String,
        targetFolderServerId: String,
        messageServerIds: List<String>,
    ): Map<String, String>? {
        commandMove.copyMessages(targetFolderServerId, messageServerIds)
        return messageServerIds.associateWith { it }
    }

    override fun search(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): List<String> {
        return commandSearch.search(folderServerId, query, requiredFlags, forbiddenFlags, performFullTextSearch)
    }

    override fun fetchPart(folderServerId: String, messageServerId: String, part: Part, bodyFactory: BodyFactory) {
        commandDownloadMessage.fetchPart(part, bodyFactory)
    }

    override fun findByMessageId(folderServerId: String, messageId: String): String? {
        return null
    }

    override fun uploadMessage(folderServerId: String, message: Message): String? {
        return commandUpload.uploadMessage(folderServerId, message)
    }

    override fun sendMessage(message: Message) {
        commandSend.sendMessage(message)
    }

    override fun createFolder(name: String, parentFolderServerId: String?) {
        commandFolderManagement.createFolder(name, parentFolderServerId)
    }

    override fun renameFolder(folderServerId: String, newName: String) {
        commandFolderManagement.renameFolder(folderServerId, newName)
    }

    override fun deleteFolder(folderServerId: String) {
        commandFolderManagement.deleteFolder(folderServerId)
    }

    override fun detectChangedFolders(): FolderChanges {
        return commandDetectChanges.detectChangedFolders()
    }

    override val supportsPushSubscriptions = true

    override fun createPushSubscription(deviceClientId: String, url: String, keys: PushSubscriptionKeys): String {
        return commandPushSubscription.createPushSubscription(deviceClientId, url, keys)
    }

    override fun verifyPushSubscription(
        subscriptionId: String,
        verificationCode: String,
        expiresAtMillis: Long,
    ): Long? {
        return commandPushSubscription.verifyPushSubscription(subscriptionId, verificationCode, expiresAtMillis)
    }

    override fun renewPushSubscription(subscriptionId: String, expiresAtMillis: Long): Long? {
        return commandPushSubscription.renewPushSubscription(subscriptionId, expiresAtMillis)
    }

    override fun destroyPushSubscription(subscriptionId: String) {
        commandPushSubscription.destroyPushSubscription(subscriptionId)
    }

    override fun parsePushVerification(payload: String): PushVerification? {
        return parsePushVerificationPayload(payload)
    }

    override fun createPusher(callback: BackendPusherCallback): BackendPusher {
        return JmapPusher(
            localAccountId = localAccountId,
            jmapClient = jmapClient,
            okHttpClient = okHttpClient,
            httpAuthentication = httpAuthentication,
            accountIdProvider = { accountId },
            callback = callback,
            logger = logger,
            powerManager = powerManager,
            alarmScheduler = alarmScheduler,
            pingIntervalMinutesFlow = config.pingIntervalMinutesFlow,
            detectChangedFolders = ::detectChangedFolders,
            refreshFolderList = { refreshFolderList() },
        )
    }

    private fun resolveAccountId(): String {
        val session = jmapClient.session.futureGetOrThrow()
        return session.getPrimaryAccount(MailAccountCapability::class.java)
            ?: session.getAccounts(MailAccountCapability::class.java).keys.firstOrNull()
            ?: throw MessagingException("No JMAP mail account found")
    }

    private fun JmapConfig.toHttpAuthentication(): HttpAuthentication {
        return BasicAuthHttpAuthentication(username, password)
    }

    private fun createJmapClient(jmapConfig: JmapConfig, httpAuthentication: HttpAuthentication): JmapClient {
        return if (jmapConfig.baseUrl == null) {
            JmapClient(httpAuthentication)
        } else {
            val baseHttpUrl = jmapConfig.baseUrl.toHttpUrlOrNull()
            JmapClient(httpAuthentication, baseHttpUrl)
        }
    }
}
