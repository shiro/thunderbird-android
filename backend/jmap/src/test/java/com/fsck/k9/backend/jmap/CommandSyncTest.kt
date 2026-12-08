package com.fsck.k9.backend.jmap

import app.k9mail.backend.testing.InMemoryBackendFolder
import app.k9mail.backend.testing.InMemoryBackendStorage
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isGreaterThan
import assertk.assertions.isInstanceOf
import assertk.assertions.isNotNull
import assertk.assertions.isNull
import com.fsck.k9.backend.api.FolderInfo
import com.fsck.k9.backend.api.SyncConfig
import com.fsck.k9.backend.api.SyncConfig.ExpungePolicy
import com.fsck.k9.backend.api.updateFolders
import com.fsck.k9.mail.AuthenticationFailedException
import com.fsck.k9.mail.FolderType
import com.fsck.k9.mail.internet.BinaryTempFileBody
import java.io.File
import java.util.EnumSet
import net.thunderbird.core.common.mail.Flag
import net.thunderbird.components.core.logging.testing.TestLogger
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Before
import org.junit.Test
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.client.http.BasicAuthHttpAuthentication

class CommandSyncTest {
    private val backendStorage = InMemoryBackendStorage()
    private val okHttpClient = OkHttpClient.Builder().build()
    private val syncListener = LoggingSyncListener()
    private val folderChangeTracker = FolderChangeTracker(backendStorage)
    private lateinit var commandDownloadMessage: CommandDownloadMessage
    private val syncConfig = SyncConfig(
        expungePolicy = ExpungePolicy.IMMEDIATELY,
        earliestPollDate = null,
        syncRemoteDeletions = true,
        maximumAutoDownloadMessageSize = 1000,
        defaultVisibleLimit = 25,
        syncFlags = EnumSet.of(Flag.SEEN, Flag.FLAGGED, Flag.ANSWERED, Flag.FORWARDED),
    )

    @Before
    fun setUp() {
        BinaryTempFileBody.setTempDirectory(File(System.getProperty("java.io.tmpdir")))
        createFolderInBackendStorage()
    }

    @Test
    fun sessionResourceWithAuthenticationError() {
        val command = createCommandSync(
            MockResponse().setResponseCode(401),
        )

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(syncListener.getNextEvent()).isEqualTo(SyncListenerEvent.SyncStarted(FOLDER_SERVER_ID))
        val failedEvent = syncListener.getNextEvent() as SyncListenerEvent.SyncFailed
        assertThat(failedEvent.exception).isNotNull().isInstanceOf<AuthenticationFailedException>()
    }

    @Test
    fun failedSyncKeepsFolderMarkedAsChanged() {
        folderChangeTracker.markChanged(listOf(FOLDER_SERVER_ID))
        backendStorage.getFolder(FOLDER_SERVER_ID).setQueryState("50:0")
        val command = createCommandSync(MockResponse().setResponseCode(401))

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(folderChangeTracker.getChangedFolders()).containsOnly(FOLDER_SERVER_ID)
    }

    @Test
    fun successfulSyncClearsChangeMark() {
        folderChangeTracker.markChanged(listOf(FOLDER_SERVER_ID))
        val command = createCommandSync(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_ids_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/blob/email/email_1.eml"),
            responseBodyFromResource("/jmap_responses/blob/email/email_2.eml"),
        )

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(folderChangeTracker.getChangedFolders()).isEmpty()
        assertThat(backendStorage.getFolder(FOLDER_SERVER_ID).lastChecked).isGreaterThan(0L)
    }

    @Test
    fun fullSyncStartingWithEmptyLocalMailbox() {
        val server = createMockWebServer(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_ids_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/blob/email/email_1.eml"),
            responseBodyFromResource("/jmap_responses/blob/email/email_2.eml"),
        )
        val baseUrl = server.url("/jmap/")
        val command = createCommandSync(baseUrl)

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)
        backendFolder.assertMessages(
            "M001" to "/jmap_responses/blob/email/email_1.eml",
            "M002" to "/jmap_responses/blob/email/email_2.eml",
        )
        backendFolder.assertQueryState("50:0")
        backendFolder.assertEmailState("50")
        syncListener.assertSyncEvents(
            SyncListenerEvent.SyncStarted(FOLDER_SERVER_ID),
            SyncListenerEvent.SyncProgress(FOLDER_SERVER_ID, completed = 1, total = 2),
            SyncListenerEvent.SyncNewMessage(FOLDER_SERVER_ID, "M001", isOldMessage = false),
            SyncListenerEvent.SyncProgress(FOLDER_SERVER_ID, completed = 2, total = 2),
            SyncListenerEvent.SyncNewMessage(FOLDER_SERVER_ID, "M002", isOldMessage = false),
            SyncListenerEvent.SyncFinished(FOLDER_SERVER_ID),
        )
        server.skipRequests(1)
        assertThat(server.takeRequest().body.readUtf8()).contains(SORT_BY_RECEIVED_AT_DESCENDING)
        server.skipRequests(1)
        server.assertRequestUrlPath("/jmap/download/test%40example.com/B001/B001?accept=application%2Foctet-stream")
        server.assertRequestUrlPath("/jmap/download/test%40example.com/B002/B002?accept=application%2Foctet-stream")
    }

    @Test
    fun failedDownloadKeepsQueryStateUnsetAndIsRetriedByNextSync() {
        val command = createCommandSync(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_ids_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/blob/email/email_1.eml"),
            MockResponse().setResponseCode(404),
            responseBodyFromResource("/jmap_responses/email/email_query_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_ids_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/blob/email/email_2.eml"),
        )
        val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsOnly("M001")
        assertThat(backendFolder.getFolderExtraString("jmapQueryState")).isNull()

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        backendFolder.assertMessages(
            "M001" to "/jmap_responses/blob/email/email_1.eml",
            "M002" to "/jmap_responses/blob/email/email_2.eml",
        )
        backendFolder.assertQueryState("50:0")
    }

    @Test
    fun fullSyncExceedingMaxObjectsInGet() {
        val command = createCommandSync(
            responseBodyFromResource("/jmap_responses/session/session_with_maxObjectsInGet_2.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_M001_to_M005.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_ids_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_ids_M003_and_M004.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_ids_M005.json"),
            responseBodyFromResource("/jmap_responses/blob/email/email_1.eml"),
            responseBodyFromResource("/jmap_responses/blob/email/email_2.eml"),
            responseBodyFromResource("/jmap_responses/blob/email/email_3.eml"),
            responseBodyFromResource("/jmap_responses/blob/email/email_3.eml"),
            responseBodyFromResource("/jmap_responses/blob/email/email_3.eml"),
        )

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)
        assertThat(backendFolder.getMessageServerIds()).containsOnly(
            "M001",
            "M002",
            "M003",
            "M004",
            "M005",
        )
        syncListener.assertSyncSuccess()
    }

    @Test
    fun fullSyncWithLocalMessagesAndDifferentMessagesInRemoteMailbox() {
        val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)
        backendFolder.createMessages(
            "M001" to "/jmap_responses/blob/email/email_1.eml",
            "M002" to "/jmap_responses/blob/email/email_2.eml",
        )
        val command = createCommandSync(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_M002_and_M003.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_ids_M003.json"),
            responseBodyFromResource("/jmap_responses/blob/email/email_3.eml"),
        )

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        backendFolder.assertMessages(
            "M002" to "/jmap_responses/blob/email/email_2.eml",
            "M003" to "/jmap_responses/blob/email/email_3.eml",
        )
        syncListener.assertSyncSuccess()
    }

    @Test
    fun fullSyncWithLocalMessagesAndEmptyRemoteMailbox() {
        val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)
        backendFolder.createMessages(
            "M001" to "/jmap_responses/blob/email/email_1.eml",
            "M002" to "/jmap_responses/blob/email/email_2.eml",
        )
        val command = createCommandSync(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_empty_result.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_empty.json"),
        )

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).isEmpty()
        backendFolder.assertEmailState("50")
        syncListener.assertSyncEvents(
            SyncListenerEvent.SyncStarted(FOLDER_SERVER_ID),
            SyncListenerEvent.SyncRemovedMessage(FOLDER_SERVER_ID, "M001"),
            SyncListenerEvent.SyncRemovedMessage(FOLDER_SERVER_ID, "M002"),
            SyncListenerEvent.SyncFinished(FOLDER_SERVER_ID),
        )
    }

    @Test
    fun deltaSyncFetchesFlagsOfChangedMessagesOnly() {
        val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)
        backendFolder.createMessages(
            "M001" to "/jmap_responses/blob/email/email_1.eml",
            "M002" to "/jmap_responses/blob/email/email_2.eml",
        )
        backendFolder.setMessageFlag("M002", Flag.SEEN, true)
        backendFolder.setQueryState("50:0")
        backendFolder.setEmailState("50")
        val server = createMockWebServer(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            // M002 is reported as added, but already cached: it must not be downloaded or reported as new.
            responseBodyFromResource("/jmap_responses/email/email_query_changes_M002_added_with_email_changes.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_keywords_M002.json"),
        )
        val command = createCommandSync(server.url("/jmap/"))

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsOnly("M002")
        assertThat(backendFolder.getMessageFlags("M002")).isEmpty()
        backendFolder.assertEmailState("51")
        syncListener.assertSyncEvents(
            SyncListenerEvent.SyncStarted(FOLDER_SERVER_ID),
            SyncListenerEvent.SyncRemovedMessage(FOLDER_SERVER_ID, "M001"),
            SyncListenerEvent.SyncFlagChanged(FOLDER_SERVER_ID, "M002"),
            SyncListenerEvent.SyncFinished(FOLDER_SERVER_ID),
        )
        server.skipRequests(1)
        assertThat(server.takeRequest().body.readUtf8()).contains(SORT_BY_RECEIVED_AT_DESCENDING)
        assertThat(server.takeRequest().body.readUtf8()).contains("\"ids\":[\"M002\"]")
    }

    @Test
    fun deltaSyncCannotCalculateEmailChanges() {
        val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)
        backendFolder.createMessages(
            "M001" to "/jmap_responses/blob/email/email_1.eml",
            "M002" to "/jmap_responses/blob/email/email_2.eml",
        )
        backendFolder.setQueryState("50:0")
        backendFolder.setEmailState("10")
        val command = createCommandSync(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource(
                "/jmap_responses/email/email_query_changes_empty_result_with_email_changes_error.json",
            ),
            responseBodyFromResource("/jmap_responses/email/email_get_keywords_M001_and_M002.json"),
        )

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(backendFolder.getMessageFlags("M001")).isEmpty()
        assertThat(backendFolder.getMessageFlags("M002")).containsOnly(Flag.SEEN)
        backendFolder.assertEmailState("51")
        syncListener.assertSyncSuccess()
    }

    @Test
    fun deltaSyncWithLocalMessagesAndDifferentMessagesInRemoteMailbox() {
        val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)
        backendFolder.createMessages(
            "M001" to "/jmap_responses/blob/email/email_1.eml",
            "M002" to "/jmap_responses/blob/email/email_2.eml",
        )
        backendFolder.setQueryState("50:0")
        val command = createCommandSync(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_changes_M001_deleted_M003_added.json"),
            responseBodyFromResource("/jmap_responses/blob/email/email_3.eml"),
            responseBodyFromResource("/jmap_responses/email/email_get_keywords_M002.json"),
        )

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsOnly("M002", "M003")
        backendFolder.assertQueryState("51:0")
        backendFolder.assertEmailState("51")
        syncListener.assertSyncSuccess()
    }

    @Test
    fun deltaSyncCannotCalculateChanges() {
        val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)
        backendFolder.createMessages(
            "M001" to "/jmap_responses/blob/email/email_1.eml",
            "M002" to "/jmap_responses/blob/email/email_2.eml",
        )
        backendFolder.setQueryState("10:0")
        val command = createCommandSync(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_changes_cannot_calculate_changes_error.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_M002_and_M003.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_ids_M003.json"),
            responseBodyFromResource("/jmap_responses/blob/email/email_3.eml"),
        )

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        assertThat(backendFolder.getMessageServerIds()).containsOnly("M002", "M003")
        backendFolder.assertQueryState("50:0")
        backendFolder.assertEmailState("50")
        syncListener.assertSyncSuccess()
    }

    @Test
    fun changedVisibleLimitTriggersFullSyncReportingOlderMessagesAsOld() {
        val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)
        backendFolder.createMessages("M001" to "/jmap_responses/blob/email/email_1.eml")
        backendFolder.setQueryState("50:0")
        backendFolder.setFolderExtraNumber("jmapHighestKnownReceivedAt", M001_RECEIVED_AT)
        backendFolder.visibleLimit = 50
        val server = createMockWebServer(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_ids_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/blob/email/email_2.eml"),
        )
        val command = createCommandSync(server.url("/jmap/"))

        command.sync(FOLDER_SERVER_ID, syncConfig, syncListener)

        syncListener.assertSyncEvents(
            SyncListenerEvent.SyncStarted(FOLDER_SERVER_ID),
            SyncListenerEvent.SyncProgress(FOLDER_SERVER_ID, completed = 1, total = 1),
            SyncListenerEvent.SyncNewMessage(FOLDER_SERVER_ID, "M002", isOldMessage = true),
            SyncListenerEvent.SyncFinished(FOLDER_SERVER_ID),
        )
        server.skipRequests(1)
        val queryRequestBody = server.takeRequest().body.readUtf8()
        assertThat(queryRequestBody).contains("\"Email/query\"")
        assertThat(queryRequestBody).contains("\"limit\":50")
    }

    @Test
    fun largeMessageStoredPartiallyAndCompletedOnDemand() {
        val server = createMockWebServer(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_ids_M001_and_M002.json"),
            responseBodyFromResource("/jmap_responses/blob/email/email_1.eml"),
            responseBodyFromResource("/jmap_responses/email/email_get_partial_M002.json"),
            responseBodyFromResource("/jmap_responses/email/email_get_partial_M002.json"),
            responseBodyFromResource("/jmap_responses/blob/email/email_2.eml"),
        )
        val command = createCommandSync(server.url("/jmap/"))
        val backendFolder = backendStorage.getFolder(FOLDER_SERVER_ID)

        command.sync(FOLDER_SERVER_ID, syncConfig.copy(maximumAutoDownloadMessageSize = 300), syncListener)

        syncListener.assertSyncSuccess()
        assertThat(backendFolder.getMessageFlags("M001")).contains(Flag.X_DOWNLOADED_FULL)
        assertThat(backendFolder.getMessageFlags("M002")).contains(Flag.X_DOWNLOADED_PARTIAL)
        server.skipRequests(4)
        assertThat(server.takeRequest().body.readUtf8()).contains("\"maxBodyValueBytes\":300")

        commandDownloadMessage.downloadCompleteMessage(FOLDER_SERVER_ID, "M002")

        assertThat(backendFolder.getMessageFlags("M002")).contains(Flag.X_DOWNLOADED_FULL)
        backendFolder.assertMessages(
            "M001" to "/jmap_responses/blob/email/email_1.eml",
            "M002" to "/jmap_responses/blob/email/email_2.eml",
        )
    }

    private fun createCommandSync(vararg mockResponses: MockResponse): CommandSync {
        val server = createMockWebServer(*mockResponses)
        return createCommandSync(server.url("/jmap/"))
    }

    private fun createCommandSync(baseUrl: HttpUrl): CommandSync {
        val httpAuthentication = BasicAuthHttpAuthentication(USERNAME, PASSWORD)
        val jmapClient = JmapClient(httpAuthentication, baseUrl)
        commandDownloadMessage = CommandDownloadMessage(
            backendStorage = backendStorage,
            jmapClient = jmapClient,
            okHttpClient = okHttpClient,
            accountId = ACCOUNT_ID,
            httpAuthentication = httpAuthentication,
            logger = TestLogger(),
        )
        return CommandSync(
            backendStorage = backendStorage,
            jmapClient = jmapClient,
            commandDownloadMessage = commandDownloadMessage,
            folderChangeTracker = folderChangeTracker,
            accountId = ACCOUNT_ID,
            logger = TestLogger(),
        )
    }

    private fun createFolderInBackendStorage() {
        backendStorage.updateFolders {
            createFolders(
                listOf(
                    FolderInfo(
                        serverId = FOLDER_SERVER_ID,
                        name = "Regular folder",
                        type = FolderType.REGULAR,
                    ),
                ),
            )
        }
    }

    private fun MockWebServer.assertRequestUrlPath(expected: String) {
        val request = takeRequest()
        val requestUrl = request.requestUrl ?: error("No request URL")
        val requestUrlPath = requestUrl.encodedPath + "?" + requestUrl.encodedQuery
        assertThat(requestUrlPath).isEqualTo(expected)
    }

    private fun InMemoryBackendFolder.assertQueryState(expected: String) {
        assertThat(getFolderExtraString("jmapQueryState")).isEqualTo(expected)
    }

    private fun InMemoryBackendFolder.setQueryState(queryState: String) {
        setFolderExtraString(name = "jmapQueryState", value = queryState)
        setFolderExtraNumber(name = "jmapQueryLimit", value = visibleLimit.toLong())
    }

    private fun InMemoryBackendFolder.assertEmailState(expected: String) {
        assertThat(getFolderExtraString("jmapEmailState")).isEqualTo(expected)
    }

    private fun InMemoryBackendFolder.setEmailState(emailState: String) {
        setFolderExtraString(name = "jmapEmailState", value = emailState)
    }

    companion object {
        private const val FOLDER_SERVER_ID = "id_folder"
        private const val USERNAME = "username"
        private const val PASSWORD = "password"
        private const val ACCOUNT_ID = "test@example.com"
        private const val M001_RECEIVED_AT = 1581418800000L // 2020-02-11T11:00:00Z
        private const val SORT_BY_RECEIVED_AT_DESCENDING =
            "\"sort\":[{\"property\":\"receivedAt\",\"isAscending\":false}]"
    }
}
