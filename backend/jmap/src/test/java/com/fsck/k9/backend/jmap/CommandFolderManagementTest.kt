package com.fsck.k9.backend.jmap

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.hasMessage
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.core.common.exception.MessagingException
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test
import rs.ltt.jmap.client.JmapClient

class CommandFolderManagementTest {
    @Test
    fun `createFolder() should send Mailbox set create and return new id`() {
        val server = createServer(
            setResponse(""""created": {"new-mailbox": {"id": "id_new"}}"""),
        )
        val testSubject = createTestSubject(server)

        val result = testSubject.createFolder(name = "New", parentFolderServerId = "id_parent")

        assertThat(result).isEqualTo("id_new")
        val body = server.takeSetRequestBody()
        assertThat(body).contains("\"Mailbox/set\"")
        assertThat(body).contains("\"name\":\"New\"")
        assertThat(body).contains("\"parentId\":\"id_parent\"")
        assertThat(body).contains("\"isSubscribed\":true")
    }

    @Test
    fun `createFolder() should throw when server didn't create mailbox`() {
        val server = createServer(
            setResponse(
                """"notCreated": {"new-mailbox": {"type": "invalidProperties", "description": "Name in use"}}""",
            ),
        )
        val testSubject = createTestSubject(server)

        assertFailure {
            testSubject.createFolder(name = "New", parentFolderServerId = null)
        }.isInstanceOf<MessagingException>()
            .hasMessage("Failed to create mailbox: Name in use")
    }

    @Test
    fun `renameFolder() should send name patch`() {
        val server = createServer(setResponse(""""updated": {"id_folder1": null}"""))
        val testSubject = createTestSubject(server)

        testSubject.renameFolder(folderServerId = "id_folder1", newName = "Renamed")

        val body = server.takeSetRequestBody()
        assertThat(body).contains("\"update\":{\"id_folder1\":{\"name\":\"Renamed\"}}")
    }

    @Test
    fun `deleteFolder() should destroy mailbox without removing emails`() {
        val server = createServer(setResponse(""""destroyed": ["id_folder1"]"""))
        val testSubject = createTestSubject(server)

        testSubject.deleteFolder("id_folder1")

        val body = server.takeSetRequestBody()
        assertThat(body).contains("\"destroy\":[\"id_folder1\"]")
        assertThat(body).contains("\"onDestroyRemoveEmails\":false")
    }

    @Test
    fun `deleteFolder() should throw when mailbox has children`() {
        val server = createServer(
            setResponse(""""notDestroyed": {"id_folder1": {"type": "mailboxHasChild"}}"""),
        )
        val testSubject = createTestSubject(server)

        assertFailure {
            testSubject.deleteFolder("id_folder1")
        }.isInstanceOf<MessagingException>()
            .hasMessage("Failed to delete mailbox: mailboxHasChild")
    }

    private fun createServer(setResponse: MockResponse): MockWebServer {
        return createMockWebServer(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            setResponse,
        )
    }

    private fun createTestSubject(server: MockWebServer): CommandFolderManagement {
        val jmapClient = JmapClient("test", "test", server.url("/jmap/"))
        return CommandFolderManagement(jmapClient, "test@example.com", TestLogger())
    }

    private fun setResponse(result: String): MockResponse {
        return MockResponse().setBody(
            """
            {
              "methodResponses": [
                ["Mailbox/set", {"accountId": "test@example.com", "oldState": "1", "newState": "2", $result}, "0"]
              ],
              "sessionState": "0"
            }
            """.trimIndent(),
        )
    }

    private fun MockWebServer.takeSetRequestBody(): String {
        skipRequests(1)
        return takeRequest().body.readUtf8()
    }
}
