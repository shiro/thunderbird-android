package com.fsck.k9.backend.jmap

import net.thunderbird.components.core.logging.Logger
import net.thunderbird.core.common.mail.Flag
import rs.ltt.jmap.client.JmapClient
import rs.ltt.jmap.common.entity.Comparator
import rs.ltt.jmap.common.entity.Email
import rs.ltt.jmap.common.entity.filter.EmailFilterCondition
import rs.ltt.jmap.common.entity.filter.Filter
import rs.ltt.jmap.common.entity.filter.FilterOperator
import rs.ltt.jmap.common.method.call.email.QueryEmailMethodCall
import rs.ltt.jmap.common.method.response.email.QueryEmailMethodResponse

private const val TAG = "CommandSearch"
private const val PAGE_SIZE = 100L
private const val MAX_RESULTS = 1000

internal class CommandSearch(
    private val jmapClient: JmapClient,
    private val accountId: String,
    private val logger: Logger,
) {
    fun search(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        performFullTextSearch: Boolean,
    ): List<String> {
        val filter = buildFilter(folderServerId, query, requiredFlags, forbiddenFlags, performFullTextSearch)
        logger.debug(tag = TAG) { "Searching in folder $folderServerId" }

        val result = mutableListOf<String>()
        do {
            val call = jmapClient.call(
                QueryEmailMethodCall.builder()
                    .accountId(accountId)
                    .filter(filter)
                    .sort(arrayOf(Comparator("receivedAt", false)))
                    .position(result.size.toLong())
                    .limit(PAGE_SIZE)
                    .build(),
            )
            val ids = call.getMainResponseBlocking<QueryEmailMethodResponse>().ids.orEmpty()
            result.addAll(ids)
        } while (ids.size >= PAGE_SIZE && result.size < MAX_RESULTS)

        return result
    }

    private fun buildFilter(
        folderServerId: String,
        query: String?,
        requiredFlags: Set<Flag>?,
        forbiddenFlags: Set<Flag>?,
        fullText: Boolean,
    ): Filter<Email> {
        val filters = mutableListOf<Filter<Email>>()
        filters += EmailFilterCondition.builder().inMailbox(folderServerId).build()

        if (!query.isNullOrBlank()) {
            filters += if (fullText) {
                EmailFilterCondition.builder().text(query).build()
            } else {
                FilterOperator.or<Email>(
                    EmailFilterCondition.builder().subject(query).build(),
                    EmailFilterCondition.builder().from(query).build(),
                    EmailFilterCondition.builder().to(query).build(),
                )
            }
        }
        requiredFlags?.mapNotNull { it.toSearchKeyword() }?.forEach {
            filters += EmailFilterCondition.builder().hasKeyword(it).build()
        }
        forbiddenFlags?.mapNotNull { it.toSearchKeyword() }?.forEach {
            filters += EmailFilterCondition.builder().notKeyword(it).build()
        }

        return if (filters.size == 1) filters.first() else FilterOperator.and<Email>(*filters.toTypedArray())
    }

    private fun Flag.toSearchKeyword(): String? = when (this) {
        Flag.SEEN -> "\$seen"
        Flag.FLAGGED -> "\$flagged"
        Flag.DRAFT -> "\$draft"
        Flag.ANSWERED -> "\$answered"
        Flag.FORWARDED -> "\$forwarded"
        else -> null
    }
}
