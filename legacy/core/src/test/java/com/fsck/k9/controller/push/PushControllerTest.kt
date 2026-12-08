package com.fsck.k9.controller.push

import assertk.assertThat
import assertk.assertions.containsExactlyInAnyOrder
import kotlin.test.Test

private const val IMAP_ACCOUNT = "imap"
private const val JMAP_ACCOUNT = "jmap"

class PushControllerTest {
    private val pushAccounts = setOf(IMAP_ACCOUNT, JMAP_ACCOUNT)
    private val requiresExactAlarms = { account: String -> account == IMAP_ACCOUNT }

    @Test
    fun `exact alarm permission missing should only gate accounts that require exact alarms`() {
        val result = pushAccounts.filterByExactAlarmPermission(
            canScheduleExactAlarms = false,
            requiresExactAlarms = requiresExactAlarms,
        )

        assertThat(result).containsExactlyInAnyOrder(JMAP_ACCOUNT)
    }

    @Test
    fun `exact alarm permission granted should keep all accounts`() {
        val result = pushAccounts.filterByExactAlarmPermission(
            canScheduleExactAlarms = true,
            requiresExactAlarms = requiresExactAlarms,
        )

        assertThat(result).containsExactlyInAnyOrder(IMAP_ACCOUNT, JMAP_ACCOUNT)
    }
}
