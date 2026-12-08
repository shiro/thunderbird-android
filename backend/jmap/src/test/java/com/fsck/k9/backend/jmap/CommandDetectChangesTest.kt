package com.fsck.k9.backend.jmap

import app.k9mail.backend.testing.InMemoryBackendStorage
import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isTrue
import com.fsck.k9.backend.api.FolderInfo
import com.fsck.k9.backend.api.updateFolders
import com.fsck.k9.mail.FolderType
import net.thunderbird.components.core.logging.testing.TestLogger
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Test
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.client.http.BasicAuthHttpAuthentication

class CommandDetectChangesTest {
    private val backendStorage = InMemoryBackendStorage().apply {
        updateFolders {
            createFolders(FOLDERS.map { FolderInfo(serverId = it, name = it, type = FolderType.REGULAR) })
        }
        // Synced folders have a query state; folders without one are always reported.
        FOLDERS.forEach { getFolder(it).setFolderExtraString("jmapQueryState", "q1") }
    }
    private val folderChangeTracker = FolderChangeTracker(backendStorage)
    private lateinit var server: MockWebServer

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun withoutStoredState_reportsAllFoldersAndSavesStates() {
        val testSubject = createTestSubject("/jmap_responses/changes/states.json")

        val result = testSubject.detectChangedFolders()

        assertThat(result.folderServerIds).containsOnly(*FOLDERS.toTypedArray())
        assertThat(result.folderListChanged).isTrue()
        assertThat(backendStorage.getExtraString("jmapChangesEmailState")).isEqualTo("e1")
        assertThat(backendStorage.getExtraString("jmapChangesMailboxState")).isEqualTo("m1")
    }

    @Test
    fun withoutChanges_makesOneRequestAndReportsNoFolders() {
        saveStates()
        val testSubject = createTestSubject("/jmap_responses/changes/changes_none.json")

        val result = testSubject.detectChangedFolders()

        assertThat(result.folderServerIds).isEmpty()
        assertThat(result.folderListChanged).isFalse()
        assertThat(server.requestCount).isEqualTo(2) // session + one API request
        assertThat(backendStorage.getExtraString("jmapChangesEmailState")).isEqualTo("e2")
        assertThat(backendStorage.getExtraString("jmapChangesMailboxState")).isEqualTo("m2")
    }

    @Test
    fun reportsMailboxesOfChangedEmailsAndMailboxesWithChangedCounts() {
        saveStates()
        val testSubject = createTestSubject("/jmap_responses/changes/changes_created_in_inbox_moved_from_sent.json")

        val result = testSubject.detectChangedFolders()

        assertThat(result.folderServerIds).containsOnly("id_inbox", "id_sent", "id_archive")
        assertThat(result.folderListChanged).isFalse()
    }

    @Test
    fun changedFolderIsReportedUntilSyncedSuccessfully() {
        saveStates()
        val testSubject = createTestSubject(
            "/jmap_responses/changes/changes_created_in_inbox_moved_from_sent.json",
            "/jmap_responses/changes/changes_none.json",
        )
        testSubject.detectChangedFolders()
        val inbox = backendStorage.getFolder("id_inbox")
        folderChangeTracker.clearChangeMark(inbox, folderChangeTracker.getChangeMark(inbox))

        val result = testSubject.detectChangedFolders()

        assertThat(result.folderServerIds).containsOnly("id_sent", "id_archive")
    }

    @Test
    fun destroyedEmail_reportsAllFolders() {
        saveStates()
        val testSubject = createTestSubject("/jmap_responses/changes/changes_destroyed.json")

        val result = testSubject.detectChangedFolders()

        assertThat(result.folderServerIds).containsOnly(*FOLDERS.toTypedArray())
    }

    @Test
    fun createdMailbox_reportsFolderListChanged() {
        saveStates()
        val testSubject = createTestSubject("/jmap_responses/changes/changes_mailbox_created.json")

        val result = testSubject.detectChangedFolders()

        assertThat(result.folderServerIds).isEmpty()
        assertThat(result.folderListChanged).isTrue()
    }

    private fun saveStates() {
        backendStorage.setExtraString("jmapChangesEmailState", "e1")
        backendStorage.setExtraString("jmapChangesMailboxState", "m1")
    }

    private fun createTestSubject(vararg responses: String): CommandDetectChanges {
        server = createMockWebServer(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            *responses.map { responseBodyFromResource(it) }.toTypedArray(),
        )
        val jmapClient = JmapClient(BasicAuthHttpAuthentication("test", "test"), server.url("/jmap/"))
        return CommandDetectChanges(backendStorage, jmapClient, folderChangeTracker, ACCOUNT_ID, TestLogger())
    }

    private companion object {
        const val ACCOUNT_ID = "test@example.com"
        val FOLDERS = listOf("id_inbox", "id_sent", "id_archive", "id_trash")
    }
}
