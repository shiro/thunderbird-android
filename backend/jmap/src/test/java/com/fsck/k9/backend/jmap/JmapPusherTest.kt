package com.fsck.k9.backend.jmap

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEmpty
import assertk.assertions.isEqualTo
import assertk.assertions.isTrue
import com.fsck.k9.backend.api.BackendAlarmScheduler
import com.fsck.k9.backend.api.BackendPusherCallback
import com.fsck.k9.backend.api.FolderChanges
import com.fsck.k9.backend.api.ScheduledAlarm
import com.fsck.k9.mail.power.PowerManager
import com.fsck.k9.mail.power.WakeLock
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import net.thunderbird.components.core.logging.testing.TestLogger
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Test
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.client.http.BasicAuthHttpAuthentication

private const val TIMEOUT_SECONDS = 10L

class JmapPusherTest {
    private val emailEvent = "event: state\ndata: {\"@type\":\"StateChange\",\"changed\":" +
        "{\"test@example.com\":{\"Email\":\"s2\"}}}\n\n"
    private val events = CopyOnWriteArrayList<String>()
    private val wakeLockHeldDuringEvents = CopyOnWriteArrayList<Boolean>()
    private val healthChanges = CopyOnWriteArrayList<Boolean>()
    private val folderListRefreshes = AtomicInteger()
    private val wakeLock = FakeWakeLock()
    private val alarmScheduler = FakeAlarmScheduler()
    private val pingIntervalMinutes = MutableStateFlow(24)
    private lateinit var server: MockWebServer
    private lateinit var testSubject: JmapPusher

    @After
    fun tearDown() {
        testSubject.stop()
        server.shutdown()
    }

    @Test
    fun connect_syncsChangedPushFoldersBeforeAnyEvent() {
        // Without a stored state, change detection reports all folders, so the first connection syncs all push folders
        start(
            listOf(stream("")),
            FolderChanges(setOf("id_inbox", "id_sent", "id_other"), folderListChanged = true),
            expectedEvents = 2,
        )

        assertThat(events.toSet()).isEqualTo(setOf("id_inbox", "id_sent"))
        assertThat(folderListRefreshes.get()).isEqualTo(1)
    }

    @Test
    fun emailStateChange_syncsOnlyChangedPushFolders_holdingWakeLock() {
        start(
            listOf(stream(emailEvent)),
            FolderChanges(emptySet(), folderListChanged = false),
            FolderChanges(setOf("id_inbox"), folderListChanged = false),
            expectedEvents = 1,
        )

        assertThat(events).containsExactly("id_inbox")
        assertThat(wakeLockHeldDuringEvents).containsExactly(true)
        assertThat(folderListRefreshes.get()).isEqualTo(0)
    }

    @Test
    fun openStream_releasesWakeLockWhileWaitingForServer() {
        // The server pauses after the event, so the pusher blocks reading the next line
        val response = stream(emailEvent + "\n").throttleBody(emailEvent.length.toLong(), 5, TimeUnit.SECONDS)
        start(
            listOf(response),
            FolderChanges(emptySet(), folderListChanged = false),
            FolderChanges(setOf("id_inbox"), folderListChanged = false),
            expectedEvents = 1,
        )

        assertThat(wakeLock.awaitReleased()).isTrue()
        assertThat(alarmScheduler.delays).isEmpty()
    }

    @Test
    fun pingInterval_followsIdleRefreshSettingAndReconnectsOnChange() {
        start(listOf(stream(""), stream("")))
        assertThat(server.takeEventSourcePing()).isEqualTo("1440")

        pingIntervalMinutes.value = 12

        assertThat(server.takeEventSourcePing()).isEqualTo("720")
    }

    @Test
    fun streamOpen_isHealthyUntilItEnds() {
        start(listOf(stream("")))

        alarmScheduler.awaitAlarm()

        assertThat(healthChanges).containsExactly(true, false)
    }

    @Test
    fun connectionFailure_retriesViaAlarmSchedulerWithoutWakeLock() {
        start(listOf(MockResponse().setResponseCode(500), stream("")))
        server.takeEventSourcePing()

        val retry = alarmScheduler.awaitAlarm()

        assertThat(retry.delayMs).isEqualTo(5_000L)
        assertThat(wakeLock.awaitReleased()).isTrue()
        assertThat(server.requestCount).isEqualTo(2)

        retry.callback()

        assertThat(server.takeEventSourcePing()).isEqualTo("1440")
    }

    private fun start(responses: List<MockResponse>, vararg changes: FolderChanges, expectedEvents: Int = 0) {
        server = createMockWebServer(
            responseBodyFromResource("/jmap_responses/session/valid_session.json"),
            *responses.toTypedArray(),
        )
        val latch = CountDownLatch(expectedEvents)
        val callback = object : BackendPusherCallback {
            override fun onPushEvent(folderServerId: String) {
                events += folderServerId
                wakeLockHeldDuringEvents += wakeLock.isHeld
                latch.countDown()
            }

            override fun onPushError(exception: Exception) = Unit
            override suspend fun onPushNotSupported() = Unit
            override fun onPushHealthChanged(healthy: Boolean) {
                healthChanges += healthy
            }
        }
        val detections = changes.iterator()
        val auth = BasicAuthHttpAuthentication("test", "test")
        testSubject = JmapPusher(
            localAccountId = "account",
            jmapClient = JmapClient(auth, server.url("/jmap/")),
            okHttpClient = OkHttpClient(),
            httpAuthentication = auth,
            accountIdProvider = { "test@example.com" },
            callback = callback,
            logger = TestLogger(),
            powerManager = object : PowerManager {
                override fun newWakeLock(tag: String) = wakeLock
            },
            alarmScheduler = alarmScheduler,
            pingIntervalMinutesFlow = pingIntervalMinutes,
            // A reconnect after the stream ends finds no further changes
            detectChangedFolders = {
                if (detections.hasNext()) detections.next() else FolderChanges(emptySet(), folderListChanged = false)
            },
            refreshFolderList = { folderListRefreshes.incrementAndGet() },
            backgroundDispatcher = Dispatchers.Unconfined,
        )
        testSubject.updateFolders(listOf("id_inbox", "id_sent"))

        testSubject.start()
        latch.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
    }

    private fun stream(body: String) = MockResponse().setHeader("Content-Type", "text/event-stream").setBody(body)

    /** Returns the `ping` parameter of the next EventSource request, skipping the session request. */
    private fun MockWebServer.takeEventSourcePing(): String? {
        while (true) {
            val url = takeRequest(TIMEOUT_SECONDS, TimeUnit.SECONDS)?.requestUrl ?: return null
            if (url.encodedPath.contains("eventsource")) return url.queryParameter("ping")
        }
    }
}

private class FakeWakeLock : WakeLock {
    private val lock = Object()

    var isHeld = false
        get() = synchronized(lock) { field }
        private set

    override fun acquire() = synchronized(lock) {
        check(!isHeld) { "Wake lock already held" }
        isHeld = true
    }

    override fun release() = synchronized(lock) {
        check(isHeld) { "Wake lock not held" }
        isHeld = false
        lock.notifyAll()
    }

    override fun acquire(timeout: Long) = throw UnsupportedOperationException()
    override fun setReferenceCounted(counted: Boolean) = throw UnsupportedOperationException()

    fun awaitReleased(): Boolean = synchronized(lock) {
        val deadline = System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(TIMEOUT_SECONDS)
        while (isHeld && System.currentTimeMillis() < deadline) lock.wait(deadline - System.currentTimeMillis())
        !isHeld
    }
}

private class FakeAlarmScheduler : BackendAlarmScheduler {
    class Alarm(val delayMs: Long, val callback: () -> Unit)

    private val alarms = LinkedBlockingQueue<Alarm>()
    val delays = CopyOnWriteArrayList<Long>()

    override fun schedule(delayMs: Long, callback: () -> Unit): ScheduledAlarm {
        delays += delayMs
        alarms += Alarm(delayMs, callback)
        return ScheduledAlarm { }
    }

    fun awaitAlarm(): Alarm = checkNotNull(alarms.poll(TIMEOUT_SECONDS, TimeUnit.SECONDS)) { "No alarm scheduled" }
}
