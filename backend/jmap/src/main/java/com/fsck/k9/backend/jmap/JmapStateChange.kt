package com.fsck.k9.backend.jmap

import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types

private val adapter: JsonAdapter<Map<String, Any?>> by lazy {
    Moshi.Builder().build().adapter(Types.newParameterizedType(Map::class.java, String::class.java, Any::class.java))
}

/**
 * Parses a JMAP `StateChange` object and returns the names of the data types that changed for [accountId].
 */
@Suppress("TooGenericExceptionCaught", "SwallowedException", "ReturnCount")
internal fun parseStateChange(json: String, accountId: String): Set<String> {
    return try {
        val root = adapter.fromJson(json) ?: return emptySet()
        if (root["@type"] != "StateChange") return emptySet()
        val changed = root["changed"] as? Map<*, *> ?: return emptySet()
        val account = changed[accountId] as? Map<*, *> ?: return emptySet()
        account.keys.filterIsInstance<String>().toSet()
    } catch (e: Exception) {
        emptySet()
    }
}
