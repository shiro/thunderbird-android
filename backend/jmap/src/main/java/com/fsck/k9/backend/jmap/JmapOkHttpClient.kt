package com.fsck.k9.backend.jmap

import okhttp3.OkHttpClient
import rs.ltt.jmap.client.api.HttpJmapApiClient

/**
 * Creates the [OkHttpClient] to share between all JMAP accounts.
 *
 * jmap-client sends session and API requests with its own static client and can't be given another one. Deriving from
 * it shares its connection pool, so API, EventSource and blob requests to a server reuse one connection (multiplexed
 * with HTTP/2) instead of opening a separate TLS connection. Credentials are added per request.
 */
fun createJmapOkHttpClient(): OkHttpClient {
    return HttpJmapApiClient.OK_HTTP_CLIENT.newBuilder()
        // Drop the library's user agent and body-level logging so credentials and message content never reach slf4j
        .apply { interceptors().clear() }
        .build()
}
