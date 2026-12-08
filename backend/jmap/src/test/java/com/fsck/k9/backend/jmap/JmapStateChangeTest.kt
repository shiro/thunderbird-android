package com.fsck.k9.backend.jmap

import assertk.assertThat
import assertk.assertions.containsOnly
import assertk.assertions.isEmpty
import org.junit.Test

class JmapStateChangeTest {
    @Test
    fun parsesChangedTypes() {
        val json = """{"@type":"StateChange","changed":{"acc1":{"Email":"s1","Mailbox":"s2"},"other":{"Thread":"x"}}}"""

        assertThat(parseStateChange(json, "acc1")).containsOnly("Email", "Mailbox")
    }

    @Test
    fun ignoresOtherAccountsAndGarbage() {
        assertThat(parseStateChange("""{"@type":"StateChange","changed":{"x":{"Email":"1"}}}""", "acc1")).isEmpty()
        assertThat(parseStateChange("not json", "acc1")).isEmpty()
        assertThat(parseStateChange("""{"@type":"Other"}""", "acc1")).isEmpty()
    }
}
