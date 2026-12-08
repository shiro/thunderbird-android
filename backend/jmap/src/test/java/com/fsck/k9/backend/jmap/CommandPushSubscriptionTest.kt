package com.fsck.k9.backend.jmap

import assertk.assertFailure
import assertk.assertThat
import assertk.assertions.contains
import assertk.assertions.doesNotContain
import assertk.assertions.isEqualTo
import assertk.assertions.isInstanceOf
import assertk.assertions.isNull
import com.fsck.k9.backend.api.PushSubscriptionKeys
import com.fsck.k9.backend.api.PushVerification
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.core.common.exception.MessagingException
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.client.http.BasicAuthHttpAuthentication

private const val EXPIRES_MILLIS = 1_800_000_000_000L
private const val EXPIRES_UTC = "2027-01-15T08:00:00Z"

class CommandPushSubscriptionTest {
    @Test
    fun `createPushSubscription() should replace subscriptions of this device`() {
        val server = createServer(
            response(
                """["PushSubscription/get", {"list": [
                    {"id": "old", "deviceClientId": "device"},
                    {"id": "other", "deviceClientId": "other-device"}
                ], "notFound": []}, "0"]""",
            ),
            response("""["PushSubscription/set", {"created": {"push": {"id": "new"}}}, "0"]"""),
        )
        val testSubject = createTestSubject(server)

        val result = testSubject.createPushSubscription(
            deviceClientId = "device",
            url = "https://push.example/endpoint",
            keys = PushSubscriptionKeys("pk", "as"),
        )

        assertThat(result).isEqualTo("new")

        server.skipRequests(1)
        val getBody = server.takeRequest().body.readUtf8()
        assertThat(getBody).contains("\"PushSubscription/get\"")
        assertThat(getBody).doesNotContain("accountId")
        val setBody = server.takeRequest().body.readUtf8()
        assertThat(setBody).contains("\"PushSubscription/set\"")
        assertThat(setBody).contains("\"deviceClientId\":\"device\"")
        assertThat(setBody).contains("\"url\":\"https://push.example/endpoint\"")
        assertThat(setBody).contains("\"keys\":{\"p256dh\":\"pk\",\"auth\":\"as\"}")
        assertThat(setBody).contains("\"types\":[\"Email\",\"Mailbox\"]")
        assertThat(setBody).contains("\"destroy\":[\"old\"]")
        assertThat(setBody).doesNotContain("accountId")
        assertThat(setBody).doesNotContain("expires")
    }

    @Test
    fun `createPushSubscription() should throw when server didn't create subscription`() {
        val server = createServer(
            response("""["PushSubscription/get", {"list": [], "notFound": []}, "0"]"""),
            response("""["PushSubscription/set", {"notCreated": {"push": {"type": "forbidden"}}}, "0"]"""),
        )
        val testSubject = createTestSubject(server)

        assertFailure {
            testSubject.createPushSubscription("device", "https://push.example/", PushSubscriptionKeys("pk", "as"))
        }.isInstanceOf<MessagingException>()
    }

    @Test
    fun `verifyPushSubscription() should send code and expiry and return server expiry`() {
        val server = createServer(
            updateAndGetResponse("""{"id": "sub", "verificationCode": "code", "expires": "2027-01-14T08:00:00Z"}"""),
        )
        val testSubject = createTestSubject(server)

        val result = testSubject.verifyPushSubscription("sub", "code", EXPIRES_MILLIS)

        assertThat(result).isEqualTo(EXPIRES_MILLIS - 24 * 60 * 60 * 1000L)
        val body = server.takeApiRequestBody()
        assertThat(body).contains("\"update\":{\"sub\":{\"verificationCode\":\"code\",\"expires\":\"$EXPIRES_UTC\"}}")
        assertThat(body).contains("\"ids\":[\"sub\"]")
    }

    @Test
    fun `verifyPushSubscription() should throw when code wasn't accepted`() {
        val server = createServer(
            response(
                """["PushSubscription/set", {"notUpdated": {"sub": {"type": "invalidProperties"}}}, "0"],
                   ["PushSubscription/get", {"list": [{"id": "sub"}], "notFound": []}, "1"]""",
            ),
        )
        val testSubject = createTestSubject(server)

        assertFailure {
            testSubject.verifyPushSubscription("sub", "code", EXPIRES_MILLIS)
        }.isInstanceOf<MessagingException>()
    }

    @Test
    fun `renewPushSubscription() should send expiry`() {
        val server = createServer(updateAndGetResponse("""{"id": "sub", "expires": "$EXPIRES_UTC"}"""))
        val testSubject = createTestSubject(server)

        val result = testSubject.renewPushSubscription("sub", EXPIRES_MILLIS)

        assertThat(result).isEqualTo(EXPIRES_MILLIS)
        assertThat(server.takeApiRequestBody()).contains("\"update\":{\"sub\":{\"expires\":\"$EXPIRES_UTC\"}}")
    }

    @Test
    fun `renewPushSubscription() should throw when subscription is gone`() {
        val server = createServer(
            response(
                """["PushSubscription/set", {"notUpdated": {"sub": {"type": "notFound"}}}, "0"],
                   ["PushSubscription/get", {"list": [], "notFound": ["sub"]}, "1"]""",
            ),
        )
        val testSubject = createTestSubject(server)

        assertFailure {
            testSubject.renewPushSubscription("sub", EXPIRES_MILLIS)
        }.isInstanceOf<MessagingException>()
    }

    @Test
    fun `destroyPushSubscription() should send destroy`() {
        val server = createServer(response("""["PushSubscription/set", {"destroyed": ["sub"]}, "0"]"""))
        val testSubject = createTestSubject(server)

        testSubject.destroyPushSubscription("sub")

        assertThat(server.takeApiRequestBody()).contains("\"destroy\":[\"sub\"]")
    }

    @Test
    fun `parsePushVerificationPayload() should only accept PushVerification`() {
        val verification = """{"@type":"PushVerification","pushSubscriptionId":"sub","verificationCode":"code"}"""

        assertThat(parsePushVerificationPayload(verification)).isEqualTo(PushVerification("sub", "code"))
        assertThat(parsePushVerificationPayload("""{"@type":"StateChange","changed":{}}""")).isNull()
        assertThat(parsePushVerificationPayload("not json")).isNull()
    }

    private fun createServer(vararg responses: MockResponse): MockWebServer {
        return createMockWebServer(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            *responses,
        )
    }

    private fun createTestSubject(server: MockWebServer): CommandPushSubscription {
        val jmapClient = JmapClient("test", "test", server.url("/jmap/"))
        val httpAuthentication = BasicAuthHttpAuthentication("test", "test")
        return CommandPushSubscription(jmapClient, OkHttpClient(), httpAuthentication, TestLogger())
    }

    private fun updateAndGetResponse(subscription: String): MockResponse {
        return response(
            """["PushSubscription/set", {"updated": {"sub": null}}, "0"],
               ["PushSubscription/get", {"list": [$subscription], "notFound": []}, "1"]""",
        )
    }

    private fun response(methodResponses: String): MockResponse {
        return MockResponse().setBody("""{"methodResponses": [$methodResponses], "sessionState": "0"}""")
    }

    private fun MockWebServer.takeApiRequestBody(): String {
        skipRequests(1)
        return takeRequest().body.readUtf8()
    }
}
