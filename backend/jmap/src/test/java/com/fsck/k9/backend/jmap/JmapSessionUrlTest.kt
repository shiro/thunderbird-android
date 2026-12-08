package com.fsck.k9.backend.jmap

import assertk.assertThat
import assertk.assertions.isEqualTo
import assertk.assertions.isNull
import org.junit.Test

class JmapSessionUrlTest {
    @Test
    fun `host uses tls and default port`() {
        assertThat(JmapSessionUrl.from("mail.example.org", 443, true))
            .isEqualTo("https://mail.example.org/.well-known/jmap")
    }

    @Test
    fun `host uses custom port without tls`() {
        assertThat(JmapSessionUrl.from("10.0.2.2", 8080, false))
            .isEqualTo("http://10.0.2.2:8080/.well-known/jmap")
    }

    @Test
    fun `url wins over port and security`() {
        assertThat(JmapSessionUrl.from("http://10.0.2.2:8080", 443, true))
            .isEqualTo("http://10.0.2.2:8080/.well-known/jmap")
    }

    @Test
    fun `url with path is kept`() {
        assertThat(JmapSessionUrl.from("https://example.org/jmap/session", 80, false))
            .isEqualTo("https://example.org/jmap/session")
    }

    @Test
    fun `invalid url returns null`() {
        assertThat(JmapSessionUrl.from("http://", null, true)).isNull()
    }
}
