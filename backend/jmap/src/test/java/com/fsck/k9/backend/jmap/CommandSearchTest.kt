package com.fsck.k9.backend.jmap

import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.core.common.mail.Flag
import okhttp3.mockwebserver.MockResponse
import org.junit.Test
import rs.ltt.jmap.client.JmapClient

class CommandSearchTest {
    @Test
    fun searchReturnsServerIdsAndSendsFilter() {
        val server = createMockWebServer(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_M001_and_M002.json"),
        )
        val command = CommandSearch(JmapClient("test", "test", server.url("/jmap/")), "test@example.com", TestLogger())

        val result = command.search("id_inbox", "hello", setOf(Flag.SEEN), setOf(Flag.FLAGGED), true)

        assertThat(result).containsExactly("M001", "M002")
        server.skipRequests(1)
        val body = server.takeRequest().body.readUtf8()
        assertThat(body).contains("\"inMailbox\":\"id_inbox\"")
        assertThat(body).contains("\"text\":\"hello\"")
        assertThat(body).contains("\"hasKeyword\":\"\$seen\"")
        assertThat(body).contains("\"notKeyword\":\"\$flagged\"")
    }

    @Test
    fun emptyResult() {
        val server = createMockWebServer(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            responseBodyFromResource("/jmap_responses/email/email_query_empty_result.json"),
        )
        val command = CommandSearch(JmapClient("test", "test", server.url("/jmap/")), "test@example.com", TestLogger())

        assertThat(command.search("id_inbox", null, null, null, false)).isEmpty()
    }
}
