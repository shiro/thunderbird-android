package com.fsck.k9.controller.push

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import net.thunderbird.feature.account.AccountIdFactory
import org.junit.Test

private const val START_MILLIS = 1_000_000L
private const val INBOX = "INBOX"
private const val SENT = "Sent"

@OptIn(ExperimentalTime::class)
class PushHealthTrackerTest {
    private val accountId = AccountIdFactory.create()
    private val pushTransportManager = FakePushTransportManager()
    private var nowMillis = START_MILLIS
    private val clock = object : Clock {
        override fun now() = Instant.fromEpochMilliseconds(nowMillis)
    }
    private val testSubject = PushHealthTracker(pushTransportManager, clock)

    @Test
    fun `direct push is covered from when it became healthy until it stops`() {
        assertThat(coveredSince()).isNull()

        nowMillis += 1_000
        testSubject.setDirectPushHealthy(accountId, true)
        val healthySinceMillis = nowMillis
        nowMillis += 1_000
        testSubject.setDirectPushHealthy(accountId, true)
        assertThat(coveredSince()).isEqualTo(healthySinceMillis)

        testSubject.setDirectPushHealthy(accountId, false)
        assertThat(coveredSince()).isNull()

        nowMillis += 1_000
        testSubject.setDirectPushHealthy(accountId, true)
        assertThat(coveredSince()).isEqualTo(nowMillis)
    }

    @Test
    fun `changing the push folders restarts coverage`() {
        testSubject.setDirectPushHealthy(accountId, true)
        assertThat(coveredSince()).isEqualTo(START_MILLIS)

        nowMillis += 1_000

        assertThat(coveredSince(setOf(INBOX, SENT))).isEqualTo(nowMillis)
    }

    @Test
    fun `unified push provides the coverage time while it's active`() {
        pushTransportManager.activeSinceMillis = mapOf(accountId to START_MILLIS + 500)

        assertThat(coveredSince()).isEqualTo(START_MILLIS + 500)
    }

    @Test
    fun `folder is covered only if it is a push folder, push is healthy and it was checked since then`() {
        assertThat(isCovered(isPushFolder = true, checkedMillis = 2_000, coveredSinceMillis = 1_000, now = 3_000))
            .isTrue()

        assertThat(isCovered(isPushFolder = false, checkedMillis = 2_000, coveredSinceMillis = 1_000, now = 3_000))
            .isFalse()
        assertThat(isCovered(isPushFolder = true, checkedMillis = 2_000, coveredSinceMillis = null, now = 3_000))
            .isFalse()
        assertThat(isCovered(isPushFolder = true, checkedMillis = 500, coveredSinceMillis = 1_000, now = 3_000))
            .isFalse()
    }

    @Test
    fun `folder is checked again after the safety net interval or if its last check is in the future`() {
        val checkedMillis = 2_000L
        val expiredMillis = checkedMillis + PUSH_SAFETY_NET_INTERVAL_MILLIS

        assertThat(isCovered(checkedMillis = checkedMillis, coveredSinceMillis = 1_000, now = expiredMillis - 1))
            .isTrue()
        assertThat(isCovered(checkedMillis = checkedMillis, coveredSinceMillis = 1_000, now = expiredMillis))
            .isFalse()
        assertThat(isCovered(checkedMillis = checkedMillis, coveredSinceMillis = 1_000, now = checkedMillis - 1))
            .isFalse()
    }

    private fun coveredSince(pushFolderServerIds: Set<String> = setOf(INBOX)) =
        testSubject.coveredSinceMillis(accountId, pushFolderServerIds)

    private fun isCovered(
        isPushFolder: Boolean = true,
        checkedMillis: Long,
        coveredSinceMillis: Long?,
        now: Long,
    ) = isCoveredByPush(isPushFolder, checkedMillis, coveredSinceMillis, now)
}
