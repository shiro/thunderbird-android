package com.fsck.k9.backend.jmap

import com.fsck.k9.backend.api.BackendAlarmScheduler
import com.fsck.k9.backend.api.BackendPusher
import com.fsck.k9.backend.api.BackendPusherCallback
import com.fsck.k9.backend.api.FolderChanges
import com.fsck.k9.mail.AuthenticationFailedException
import com.fsck.k9.mail.power.PowerManager
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import net.thunderbird.components.core.logging.Logger
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okio.BufferedSource
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.client.event.CloseAfter
import rs.ltt.jmap.client.http.HttpAuthentication
import rs.ltt.jmap.common.entity.Email
import rs.ltt.jmap.common.entity.Mailbox

private const val TAG = "JmapPusher"
private const val READ_TIMEOUT_MARGIN_SECONDS = 60L
private const val INITIAL_BACKOFF_MS = 5_000L
private const val MAX_BACKOFF_MS = 5 * 60_000L
private const val ERROR_REPORT_THRESHOLD = 3

/**
 * Listens to the JMAP EventSource (Server-Sent Events) endpoint and triggers a sync of the changed push folders
 * whenever the server reports a state change for emails or mailboxes, and after every (re)connect.
 *
 * The server pings every [pingIntervalMinutesFlow] minutes (the account's IDLE refresh setting). Like IMAP IDLE, a wake
 * lock is held except while blocked waiting for the server or for a retry, and retries use [alarmScheduler] so that
 * the backoff keeps counting in deep sleep.
 */
@Suppress("TooManyFunctions", "ReturnCount", "NestedBlockDepth", "MagicNumber")
internal class JmapPusher(
    localAccountId: String,
    private val jmapClient: JmapClient,
    private val okHttpClient: OkHttpClient,
    private val httpAuthentication: HttpAuthentication,
    private val accountIdProvider: () -> String,
    private val callback: BackendPusherCallback,
    private val logger: Logger,
    powerManager: PowerManager,
    private val alarmScheduler: BackendAlarmScheduler,
    private val pingIntervalMinutesFlow: Flow<Int>,
    private val detectChangedFolders: () -> FolderChanges,
    private val refreshFolderList: () -> Unit,
    backgroundDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BackendPusher {
    private val wakeLock = powerManager.newWakeLock("$TAG-$localAccountId")
    private val coroutineScope = CoroutineScope(backgroundDispatcher)

    private val lock = Object()
    private var folderServerIds: Set<String> = emptySet()
    private var thread: Thread? = null
    private var activeCall: Call? = null
    private var running = false
    private var wakeUp = false

    @Volatile
    private var pingSeconds = 0L

    override fun start() {
        synchronized(lock) {
            if (running) return
            running = true
        }
        coroutineScope.launch {
            pingIntervalMinutesFlow.collect { minutes -> onPingIntervalChanged(minutes) }
        }
    }

    /** Connects once the interval is known and reconnects whenever it changes, so the server uses the new one. */
    private fun onPingIntervalChanged(minutes: Int) {
        synchronized(lock) {
            if (!running) return
            pingSeconds = minutes.coerceAtLeast(1) * 60L
            if (thread == null) {
                thread = Thread({ runLoop() }, "JmapPusher").apply {
                    isDaemon = true
                    start()
                }
            } else {
                reconnect()
            }
        }
    }

    override fun updateFolders(folderServerIds: Collection<String>) {
        synchronized(lock) { this.folderServerIds = folderServerIds.toSet() }
    }

    override fun stop() {
        val threadToJoin: Thread?
        synchronized(lock) {
            running = false
            coroutineScope.cancel()
            activeCall?.cancel()
            lock.notifyAll()
            threadToJoin = thread
            thread = null
        }
        threadToJoin?.interrupt()
    }

    override fun reconnect() {
        synchronized(lock) {
            activeCall?.cancel()
            wakeUp()
        }
    }

    private fun isRunning() = synchronized(lock) { running }

    private fun runLoop() {
        wakeLock.acquire()
        try {
            pushLoop()
        } finally {
            wakeLock.release()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun pushLoop() {
        var backoff = INITIAL_BACKOFF_MS
        var failures = 0
        while (isRunning()) {
            try {
                val connected = listen { backoff = INITIAL_BACKOFF_MS; failures = 0 }
                if (!connected) return
            } catch (e: AuthenticationFailedException) {
                if (!isRunning()) return
                callback.onPushError(e)
                backoff = MAX_BACKOFF_MS
            } catch (e: Exception) {
                if (!isRunning()) return
                logger.warn(tag = TAG, throwable = e) { "EventSource connection failed" }
                failures++
                if (failures == ERROR_REPORT_THRESHOLD) callback.onPushError(e)
            }
            if (!waitForRetry(backoff)) return
            backoff = (backoff * 2).coerceAtMost(MAX_BACKOFF_MS)
        }
    }

    /**
     * Waits for the retry alarm unless woken earlier by [reconnect] or [stop], without holding the wake lock.
     * Returns `false` if stopped.
     */
    private fun waitForRetry(delayMs: Long): Boolean {
        synchronized(lock) {
            if (wakeUp || !running) {
                wakeUp = false
                return running
            }
        }
        val alarm = alarmScheduler.schedule(delayMs) { wakeUp() }
        wakeLock.release()
        try {
            synchronized(lock) {
                while (!wakeUp && running) lock.wait()
                wakeUp = false
                return running
            }
        } catch (_: InterruptedException) {
            return false
        } finally {
            wakeLock.acquire()
            alarm.cancel()
        }
    }

    private fun wakeUp() {
        synchronized(lock) {
            wakeUp = true
            lock.notifyAll()
        }
    }

    /** Returns `false` when push isn't supported and the loop should end. */
    private fun listen(onConnected: () -> Unit): Boolean {
        // A reconnect requested from here on, or a late retry alarm before, must not skip the next backoff
        synchronized(lock) { wakeUp = false }
        val session = jmapClient.session.futureGetOrThrow()
        val pingSeconds = pingSeconds
        val url = runCatching {
            session.getEventSourceUrl(listOf(Email::class.java, Mailbox::class.java), CloseAfter.NO, pingSeconds)
        }.getOrNull()
        if (url == null) {
            runBlocking { callback.onPushNotSupported() }
            return false
        }
        val request = Request.Builder()
            .url(url)
            .header("Accept", "text/event-stream")
            .apply { httpAuthentication.authenticate(this) }
            .build()

        // A silently dropped connection fails when no line arrives within this timeout, under two ping intervals
        val call = okHttpClient.newBuilder()
            .retryOnConnectionFailure(true)
            .readTimeout(pingSeconds + READ_TIMEOUT_MARGIN_SECONDS, TimeUnit.SECONDS)
            .build()
            .newCall(request)
        synchronized(lock) {
            if (!running) return false
            // reconnect() was called before there was a call to cancel; waitForRetry() returns immediately
            if (wakeUp) return true
            activeCall = call
        }
        try {
            call.execute().use { response ->
                if (response.code == 401) throw AuthenticationFailedException("Authentication failed")
                if (!response.isSuccessful) throw IOException("EventSource returned ${response.code}")
                onConnected()
                callback.onPushHealthChanged(true)
                // Catches up on changes missed while disconnected; the first connection syncs all push folders.
                checkForChanges()
                val source = response.body.source()
                val data = StringBuilder()
                while (true) {
                    val line = source.readLineWithoutWakeLock() ?: break
                    when {
                        line.isEmpty() -> {
                            if (data.isNotEmpty()) handleData(data.toString())
                            data.clear()
                        }
                        line.startsWith("data:") -> data.append(line.removePrefix("data:").trimStart())
                    }
                }
            }
        } finally {
            synchronized(lock) { activeCall = null }
            callback.onPushHealthChanged(false)
        }
        return true
    }

    /** Releases the wake lock while blocked waiting for the server; holds it again as soon as a line arrives. */
    private fun BufferedSource.readLineWithoutWakeLock(): String? {
        wakeLock.release()
        try {
            return readUtf8Line()
        } finally {
            wakeLock.acquire()
        }
    }

    private fun handleData(data: String) {
        val changed = parseStateChange(data, accountIdProvider())
        if (Email::class.java.simpleName in changed || Mailbox::class.java.simpleName in changed) {
            checkForChanges()
        }
    }

    private fun pushFolders() = synchronized(lock) { folderServerIds }

    /**
     * Refreshes the folder list if needed and notifies the push folders with changes. Falls back to all push folders
     * when the changes can't be determined.
     */
    @Suppress("TooGenericExceptionCaught")
    private fun checkForChanges() {
        val changes = try {
            detectChangedFolders()
        } catch (e: Exception) {
            logger.warn(tag = TAG, throwable = e) { "Couldn't determine changed folders, notifying all folders" }
            null
        }

        if (changes?.folderListChanged == true) {
            try {
                refreshFolderList()
            } catch (e: Exception) {
                logger.warn(tag = TAG, throwable = e) { "Failed to refresh folder list" }
            }
        }

        val folders = pushFolders().filter { changes == null || it in changes.folderServerIds }
        logger.debug(tag = TAG) { "Notifying ${folders.size} folders" }
        folders.forEach { callback.onPushEvent(it) }
    }
}
