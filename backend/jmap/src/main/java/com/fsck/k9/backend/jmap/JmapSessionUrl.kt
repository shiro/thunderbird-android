package com.fsck.k9.backend.jmap

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

object JmapSessionUrl {
    private const val WELL_KNOWN_PATH = ".well-known/jmap"

    /**
     * Derive the JMAP session URL from a host name or full URL.
     */
    @JvmStatic
    fun from(host: String, port: Int?, useTls: Boolean): String? {
        val trimmed = host.trim()
        return if (trimmed.contains("://")) {
            fromUrl(trimmed)
        } else {
            fromHost(trimmed, port, useTls)
        }
    }

    private fun fromUrl(value: String): String? {
        val url = value.toHttpUrlOrNull() ?: return null
        val hasPath = url.pathSegments.any { it.isNotEmpty() }
        return if (hasPath) {
            url.toString()
        } else {
            url.newBuilder().addPathSegments(WELL_KNOWN_PATH).build().toString()
        }
    }

    private fun fromHost(host: String, port: Int?, useTls: Boolean): String? {
        val scheme = if (useTls) "https" else "http"
        val base = "$scheme://$host".toHttpUrlOrNull() ?: return null
        val defaultPort = if (useTls) 443 else 80
        val builder = base.newBuilder().addPathSegments(WELL_KNOWN_PATH)
        if (port != null && port > 0 && port != defaultPort) builder.port(port)
        return builder.build().toString()
    }
}

fun com.fsck.k9.mail.ServerSettings.toJmapSessionUrl(): String? {
    return JmapSessionUrl.from(
        host = host,
        port = port,
        useTls = connectionSecurity != com.fsck.k9.mail.ConnectionSecurity.NONE,
    )
}
