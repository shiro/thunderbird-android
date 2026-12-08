package com.fsck.k9.backend.jmap

import assertk.assertThat
import assertk.assertions.isEqualTo
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import org.junit.Test
import rs.ltt.jmap.client.JmapClient

class JmapOkHttpClientTest {
    @Test
    fun `requests should reuse the connection opened by jmap-client`() {
        val server = createMockWebServer(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            MockResponse(),
        )
        val testSubject = createJmapOkHttpClient()
        JmapClient("test", "test", server.url("/jmap/")).session.futureGetOrThrow()

        testSubject.newCall(Request.Builder().url(server.url("/download")).build()).execute().close()

        assertThat(server.takeRequest().sequenceNumber).isEqualTo(0)
        assertThat(server.takeRequest().sequenceNumber).isEqualTo(1)
    }
}
