package io.valroot.core.evm

import io.valroot.core.model.ExactInteger
import io.valroot.core.model.parseBounded
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/** What Etherscan answered for one window of internal transactions. */
sealed interface EtherscanAnswer {
    /** The window's internal transactions, each with the JSON saved for it. */
    data class Entries(
        val entries: List<Pair<EtherscanInternal, String>>,
    ) : EtherscanAnswer

    /** A refusal: a missing or invalid key, a plan without this chain, a rate limit, or another error. */
    data class Refused(
        val reason: String,
    ) : EtherscanAnswer
}

/** One internal transaction (a value-moving call inside a transaction) as Etherscan lists it. */
data class EtherscanInternal(
    val hash: String,
    val blockNumber: Long,
    val timestampMillis: Long,
    val from: String,
    val to: String?,
    val value: ExactInteger,
    /** The call's place in the transaction's call tree, such as `0_1`; empty or `0` for the top-level call. */
    val traceId: String,
    val reverted: Boolean,
) {
    val key: String get() = "$hash:${traceId.ifEmpty { "-" }}"

    val topLevel: Boolean get() = traceId.isEmpty() || traceId == "0"
}

/**
 * Etherscan's V2 API for HyperEVM's internal transactions by address (`txlistinternal`), an optional paid source of
 * HYPE that contracts pay an address, which Alchemy does not list. The host appends the key; queries carry none.
 */
object Etherscan {
    const val BASE_URL = "https://api.etherscan.io/v2/api"

    /** Results one answer holds at most; a full window is split. */
    const val MAX_RESULTS = 10_000

    const val SOURCE = "etherscan-internal"

    private val json = Json { ignoreUnknownKeys = true }

    /** The query for [address]'s internal transactions on HyperEVM in blocks [fromBlock]..[toBlock], oldest first. */
    fun internalQuery(
        address: String,
        fromBlock: Long,
        toBlock: Long,
    ): String {
        require(fromBlock in 0..toBlock)
        return "?chainid=${HyperEvm.CHAIN}&module=account&action=txlistinternal&address=${evmAddress(address)}" +
            "&startblock=$fromBlock&endblock=$toBlock&page=1&offset=$MAX_RESULTS&sort=asc"
    }

    /** Whether [query] is one [internalQuery] builds; the transport sends nothing else. */
    fun allowed(query: String): Boolean = QUERY.matches(query)

    fun parseInternal(payload: String): EtherscanAnswer {
        val root =
            runCatching { json.parseBounded(payload).jsonObject }.getOrNull()
                ?: return EtherscanAnswer.Refused("Etherscan returned an unreadable answer")
        val status = (root["status"] as? JsonPrimitive)?.content
        val result = root["result"]
        if (status != "1") {
            if (result is JsonArray && result.isEmpty()) return EtherscanAnswer.Entries(emptyList())
            val text = (result as? JsonPrimitive)?.content.orEmpty().lowercase()
            return EtherscanAnswer.Refused(
                when {
                    "rate limit" in text -> "Etherscan asked to slow down"
                    "api key" in text -> "Etherscan did not accept the API key"
                    "not supported" in text || "upgrade" in text || "plan" in text -> "The Etherscan plan does not include HyperEVM"
                    else -> "Etherscan could not list internal transactions"
                },
            )
        }
        return EtherscanAnswer.Entries(
            (result as JsonArray).map { element ->
                val o = element.jsonObject
                EtherscanInternal(
                    Alchemy.hash(o.text("hash")),
                    o.text("blockNumber").toLong(),
                    o.text("timeStamp").toLong() * 1000,
                    evmAddress(o.text("from")),
                    o.text("to").takeIf { it.isNotEmpty() }?.let(::evmAddress),
                    evmQuantity(o.text("value").ifEmpty { "0" }),
                    o.text("traceId").take(200),
                    o.text("isError") == "1",
                ) to o.toString()
            },
        )
    }

    /** A saved entry. */
    fun parseSaved(raw: String): EtherscanInternal =
        (parseInternal("""{"status":"1","message":"OK","result":[$raw]}""") as EtherscanAnswer.Entries).entries.single().first

    /**
     * Internal transfers for the decoder: reverted calls and top-level calls Alchemy already lists as the transaction's
     * coin transfer are left out; the rest are numbered by their place in each transaction's call tree.
     */
    fun transfers(
        entries: Collection<EtherscanInternal>,
        listed: Map<String, EvmTransaction>,
    ): List<EvmInternalTransfer> =
        entries
            .filter { !it.reverted && it.value.sign > 0 }
            .filterNot { entry ->
                entry.topLevel && listed[entry.hash]?.let { it.from == entry.from && it.to == entry.to && it.value == entry.value } == true
            }.groupBy { it.hash }
            .flatMap { (_, calls) ->
                calls.sortedBy { it.traceId }.mapIndexed { index, call ->
                    EvmInternalTransfer(
                        call.hash,
                        call.blockNumber,
                        index,
                        call.timestampMillis,
                        call.from,
                        call.to,
                        call.value,
                        success = true,
                        source = SOURCE,
                    )
                }
            }

    private fun JsonObject.text(key: String): String =
        (this[key] as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content.orEmpty()

    private val QUERY =
        Regex(
            "\\?chainid=999&module=account&action=txlistinternal&address=0x[0-9a-f]{40}&startblock=\\d{1,12}&endblock=\\d{1,12}" +
                "&page=1&offset=10000&sort=asc",
        )
}
