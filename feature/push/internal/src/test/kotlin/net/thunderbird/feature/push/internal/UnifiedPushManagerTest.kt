package net.thunderbird.feature.push.internal

import assertk.assertThat
import assertk.assertions.containsExactly
import assertk.assertions.isEqualTo
import assertk.assertions.isFalse
import assertk.assertions.isNull
import assertk.assertions.isTrue
import com.fsck.k9.backend.api.PushVerification
import kotlin.time.Clock
import kotlin.time.ExperimentalTime
import kotlin.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import net.thunderbird.components.core.logging.testing.TestLogger
import net.thunderbird.feature.account.AccountId
import net.thunderbird.feature.account.AccountIdFactory
import org.junit.Test

private const val START_MILLIS = 1_000_000_000_000L
private const val DISTRIBUTOR = "org.example.distributor"
private val ENDPOINT = PushEndpoint(url = "https://push.example/endpoint", p256dh = "pk", auth = "as")

@OptIn(ExperimentalTime::class, ExperimentalCoroutinesApi::class)
class UnifiedPushManagerTest {
    private val accountId = AccountIdFactory.create()
    private val store = FakeUnifiedPushStore()
    private val distributors = FakeUnifiedPushDistributors()
    private val client = FakePushSubscriptionClient()
    private val workScheduler = FakePushWorkScheduler()
    private var nowMillis = START_MILLIS
    private val clock = object : Clock {
        override fun now() = Instant.fromEpochMilliseconds(nowMillis)
    }
    private val testSubject = UnifiedPushManager(store, distributors, client, workScheduler, clock, TestLogger())

    @Test
    fun `verified subscription replaces the direct connection`() {
        createSubscription()
        assertThat(testSubject.isExternalPushActive(accountId)).isFalse()

        testSubject.verify(accountId, PushVerification("sub", "code"))

        assertThat(testSubject.isExternalPushActive(accountId)).isTrue()
        assertThat(client.verified).containsExactly("sub" to "code")
        assertThat(workScheduler.syncs).containsExactly(accountId)
    }

    @Test
    fun `unverified subscription keeps the direct connection and is retried after the timeout`() {
        createSubscription()
        nowMillis += VERIFICATION_TIMEOUT_MILLIS + 1

        testSubject.renew()

        assertThat(testSubject.isExternalPushActive(accountId)).isFalse()
        assertThat(distributors.registered).containsExactly(accountId, accountId)
        assertThat(store.getState(accountId)?.status).isEqualTo(SubscriptionStatus.REGISTERING)
    }

    @Test
    fun `verification of a replaced subscription is ignored`() {
        createSubscription()

        testSubject.verify(accountId, PushVerification("old-sub", "code"))

        assertThat(testSubject.isExternalPushActive(accountId)).isFalse()
        assertThat(client.verified).containsExactly()
    }

    @Test
    fun `push message enqueues sync, verification enqueues verify`() {
        testSubject.setPushAccounts(setOf(accountId))

        testSubject.onMessage(accountId, """{"@type":"StateChange"}""".toByteArray(), decrypted = true)
        testSubject.onMessage(accountId, byteArrayOf(1, 2, 3), decrypted = false)
        testSubject.onMessage(accountId, "verification".toByteArray(), decrypted = true)

        assertThat(workScheduler.syncs).containsExactly(accountId, accountId)
        assertThat(workScheduler.verifications).containsExactly(accountId to PushVerification("sub", "code"))
    }

    @Test
    fun `renewal extends subscriptions that expire soon`() {
        createSubscription()
        testSubject.verify(accountId, PushVerification("sub", "code"))
        nowMillis += SUBSCRIPTION_LIFETIME_MILLIS - RENEWAL_THRESHOLD_MILLIS + 1

        testSubject.renew()

        assertThat(client.renewed).containsExactly("sub")
        assertThat(testSubject.isExternalPushActive(accountId)).isTrue()
        assertThat(
            workScheduler.renewalDelays.last(),
        ).isEqualTo(SUBSCRIPTION_LIFETIME_MILLIS - RENEWAL_THRESHOLD_MILLIS)
    }

    @Test
    fun `failed renewal before a short server expiry reports the change`() = runTest {
        val changes = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            testSubject.changes.collect { changes += it }
        }
        client.serverLifetimeMillis = 12 * 60 * 60 * 1000L
        createSubscription()
        testSubject.verify(accountId, PushVerification("sub", "code"))
        assertThat(workScheduler.renewalDelays).containsExactly(6 * 60 * 60 * 1000L)
        client.renewFails = true
        nowMillis += workScheduler.renewalDelays.single()
        changes.clear()

        testSubject.renew()

        assertThat(testSubject.isExternalPushActive(accountId)).isFalse()
        assertThat(changes.size).isEqualTo(1)
    }

    @Test
    fun `temporarily unavailable distributor uses the direct connection until the next message`() = runTest {
        val changes = mutableListOf<Unit>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            testSubject.changes.collect { changes += it }
        }
        createSubscription()
        testSubject.verify(accountId, PushVerification("sub", "code"))
        changes.clear()

        testSubject.onTempUnavailable(accountId)

        assertThat(testSubject.isExternalPushActive(accountId)).isFalse()
        assertThat(changes.size).isEqualTo(1)

        testSubject.onMessage(accountId, byteArrayOf(), decrypted = true)

        assertThat(testSubject.isExternalPushActive(accountId)).isTrue()
    }

    @Test
    fun `uninstalling the chosen distributor falls back to the direct connection`() {
        createSubscription()
        testSubject.verify(accountId, PushVerification("sub", "code"))
        // Like the connector, which forgets the saved distributor once it's uninstalled
        distributors.chosenDistributor = null

        assertThat(testSubject.onDistributorRemoved("org.example.other")).isFalse()
        assertThat(testSubject.onDistributorRemoved(DISTRIBUTOR)).isTrue()
        assertThat(testSubject.isExternalPushActive(accountId)).isFalse()
        assertThat(store.getState(accountId)).isNull()
        assertThat(testSubject.onDistributorRemoved(DISTRIBUTOR)).isFalse()
    }

    @Test
    fun `external push is active since verification until the subscription expires`() {
        createSubscription()
        nowMillis += 5_000L
        testSubject.verify(accountId, PushVerification("sub", "code"))
        val verifiedAtMillis = nowMillis

        assertThat(testSubject.externalPushActiveSinceMillis(accountId)).isEqualTo(verifiedAtMillis)

        nowMillis += SUBSCRIPTION_LIFETIME_MILLIS
        assertThat(testSubject.externalPushActiveSinceMillis(accountId)).isNull()
    }

    private fun createSubscription() {
        testSubject.setPushAccounts(setOf(accountId))
        testSubject.useDistributor(DISTRIBUTOR)
        testSubject.onNewEndpoint(accountId, ENDPOINT)
        testSubject.subscribe(accountId)
    }
}

private class FakeUnifiedPushStore : UnifiedPushStore {
    private val states = mutableMapOf<AccountId, SubscriptionState>()
    private val endpoints = mutableMapOf<AccountId, PushEndpoint>()
    private val unavailable = mutableSetOf<AccountId>()

    override var pushAccounts: Set<AccountId> = emptySet()
    override var isPromptDeclined = false
    override var chosenDistributor: String? = null

    override fun getDeviceClientId(accountId: AccountId) = "device"
    override fun getState(accountId: AccountId) = states[accountId]
    override fun setState(accountId: AccountId, state: SubscriptionState?) {
        if (state == null) states.remove(accountId) else states[accountId] = state
    }

    override fun getEndpoint(accountId: AccountId) = endpoints[accountId]
    override fun setEndpoint(accountId: AccountId, endpoint: PushEndpoint?) {
        if (endpoint == null) endpoints.remove(accountId) else endpoints[accountId] = endpoint
    }

    override fun isTemporarilyUnavailable(accountId: AccountId) = accountId in unavailable
    override fun setTemporarilyUnavailable(accountId: AccountId, unavailable: Boolean) {
        if (unavailable) this.unavailable += accountId else this.unavailable -= accountId
    }

    override fun removeAccount(accountId: AccountId) {
        states.remove(accountId)
        endpoints.remove(accountId)
    }
}

private class FakeUnifiedPushDistributors : UnifiedPushDistributors {
    var chosenDistributor: String? = null
    val registered = mutableListOf<AccountId>()

    override fun getInstalled() = listOfNotNull(chosenDistributor)
    override fun getSaved() = chosenDistributor
    override fun choose(packageName: String) {
        chosenDistributor = packageName
    }

    override fun stopWatchingRemoval() = Unit

    override fun getName(packageName: String) = packageName
    override fun register(accountId: AccountId) {
        registered += accountId
    }

    override fun unregister(accountId: AccountId) = Unit
}

private class FakePushSubscriptionClient : PushSubscriptionClient {
    val verified = mutableListOf<Pair<String, String>>()
    val renewed = mutableListOf<String>()
    var serverLifetimeMillis: Long? = null
    var renewFails = false

    override fun create(accountId: AccountId, deviceClientId: String, endpoint: PushEndpoint) = "sub"

    override fun verify(accountId: AccountId, verification: PushVerification, expiresAtMillis: Long): Long {
        verified += verification.pushSubscriptionId to verification.verificationCode
        return serverLifetimeMillis?.let { START_MILLIS + it } ?: expiresAtMillis
    }

    override fun renew(accountId: AccountId, subscriptionId: String, expiresAtMillis: Long): Long {
        if (renewFails) error("Renewal failed")
        renewed += subscriptionId
        return expiresAtMillis
    }

    override fun destroy(accountId: AccountId, subscriptionId: String) = Unit

    override fun parseVerification(accountId: AccountId, payload: String): PushVerification? {
        return if (payload == "verification") PushVerification("sub", "code") else null
    }
}

private class FakePushWorkScheduler : PushWorkScheduler {
    val syncs = mutableListOf<AccountId>()
    val verifications = mutableListOf<Pair<AccountId, PushVerification>>()
    val renewalDelays = mutableListOf<Long>()

    override fun enqueueSubscribe(accountId: AccountId) = Unit
    override fun enqueueVerify(accountId: AccountId, verification: PushVerification) {
        verifications += accountId to verification
    }

    override fun enqueueDestroy(accountId: AccountId, subscriptionId: String) = Unit
    override fun enqueueSync(accountId: AccountId) {
        syncs += accountId
    }

    override fun setRenewalEnabled(enabled: Boolean) = Unit
    override fun scheduleRenewal(accountId: AccountId, delayMillis: Long) {
        renewalDelays += delayMillis
    }

    override fun cancelRenewal(accountId: AccountId) = Unit
}
