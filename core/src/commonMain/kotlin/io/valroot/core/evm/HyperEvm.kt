package io.valroot.core.evm

import io.valroot.core.model.ExactInteger
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** One transfer from Alchemy's per-network `alchemy_getAssetTransfers`, as saved: external HYPE or an ERC-20. */
data class HyperEvmTransfer(
    val uniqueId: String,
    val hash: String,
    val blockNumber: Long,
    val from: String,
    val to: String?,
    val erc20: Boolean,
    val value: ExactInteger,
    val contract: String?,
    val decimals: Int?,
    val symbol: String,
    /** The JSON Alchemy returned, which is what is saved. */
    val raw: String,
) {
    /** The log index of a token transfer (`<hash>:log:<n>`), or null for a coin transfer. */
    val logIndex: Int? get() = uniqueId.substringAfter(":log:", "").toIntOrNull()
}

/** A block's identity: its time and hash. */
data class HyperEvmBlock(
    val number: Long,
    val timestampMillis: Long,
    val hash: String,
)

/** A HyperEVM system transaction: how HyperCore credits the EVM (a native payment, or a token `transfer` call). */
data class HyperEvmSystemTransaction(
    val from: String,
    val to: String?,
    val value: ExactInteger,
    val input: String,
)

/** A contract's answer to `decimals()` at one block. */
sealed interface TokenDecimals {
    data class Known(
        val decimals: Int,
    ) : TokenDecimals

    /**
     * The call reverted, or succeeded without a number from 0 to 255: the contract states no decimals at that block, so
     * reading it at the same block again cannot give them.
     */
    data object Absent : TokenDecimals

    /** No single reply, or a provider error other than a revert; a later read may give the decimals. */
    data object Unavailable : TokenDecimals
}

/**
 * HyperEVM (chain 999). Alchemy serves it through per-network JSON-RPC only: its wallet-wide transfer list does not
 * cover the chain, and it lists no contract-made transfers. History is read with `alchemy_getAssetTransfers` over fixed
 * block ranges, once to and once from the address. Transfers HyperCore sends come from system addresses as system
 * transactions; HyperEVM's own RPC lists those per block (`eth_getSystemTxsByBlockNumber`), which confirms each credit.
 */
object HyperEvm {
    const val CHAIN = 999L

    /** HyperEVM's official RPC, used only for system transactions; requests carry block numbers and no address. */
    const val SYSTEM_RPC_URL = "https://rpc.hyperliquid.xyz/evm"
    const val SYSTEM_METHOD = "eth_getSystemTxsByBlockNumber"

    /** The address HyperCore credits HYPE from. */
    const val HYPE_SYSTEM = "0x2222222222222222222222222222222222222222"

    /** Blocks one transfer request covers; history is read range by range, and progress is saved after each. */
    const val RANGE_BLOCKS = 5_000_000L

    const val PAGE_SIZE = 1000

    /** The provider of HyperEVM balances read at a block, which stand for the address's current holdings there. */
    val BALANCE_PROVIDER =
        io.valroot.core.model
            .ProviderId("hyperevm-rpc")
    const val BATCH = 50

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * Whether [address] is a HyperCore system address: HYPE's, or `0x20` followed by zeros and a token index. Transfers
     * from these are credits from HyperCore.
     */
    fun isSystem(address: String): Boolean =
        address == HYPE_SYSTEM || (address.length == 42 && address.startsWith("0x20") && address.substring(4, 26).all { it == '0' })

    /**
     * Transfers [from] (when [outgoing]) or to [address] in blocks [fromBlock]..[toBlock] (null: the latest), oldest first.
     * NFTs are not read on HyperEVM.
     */
    fun transfersBody(
        address: String,
        outgoing: Boolean,
        fromBlock: Long,
        toBlock: Long?,
        pageKey: String? = null,
        maxCount: Int = PAGE_SIZE,
    ): String {
        require(fromBlock >= 0 && (toBlock == null || toBlock >= fromBlock) && maxCount in 1..PAGE_SIZE)
        val params =
            buildJsonObject {
                put("fromBlock", hex(fromBlock))
                put("toBlock", toBlock?.let(::hex) ?: "latest")
                put(if (outgoing) "fromAddress" else "toAddress", evmAddress(address))
                put("category", buildJsonArray { listOf("external", "erc20").forEach { add(JsonPrimitive(it)) } })
                put("order", "asc")
                put("excludeZeroValue", false)
                put("withMetadata", false)
                put("maxCount", hex(maxCount.toLong()))
                pageKey?.let { put("pageKey", it) }
            }
        return buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", "alchemy_getAssetTransfers")
            put("params", buildJsonArray { add(params) })
        }.toString()
    }

    /** One page of transfers and the key of the next, or null on the last page. */
    fun parseTransfers(payload: String): Pair<List<HyperEvmTransfer>, String?> {
        val root = json.parseToJsonElement(payload).jsonObject
        root["error"]?.let { throw IllegalStateException("Alchemy could not list HyperEVM transfers") }
        val result = requireNotNull(root["result"] as? JsonObject) { "Transfers not available" }
        val transfers = result["transfers"]!!.jsonArray.mapNotNull { parseTransfer(it.toString()) }
        return transfers to (result["pageKey"] as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    /** A saved transfer; null for categories not read here. */
    fun parseTransfer(raw: String): HyperEvmTransfer? {
        val item = json.parseToJsonElement(raw).jsonObject
        val category = item.text("category")
        if (category != "external" && category != "erc20") return null
        val contract = item["rawContract"] as? JsonObject
        val erc20 = category == "erc20"
        return HyperEvmTransfer(
            requireNotNull(item.text("uniqueId")),
            Alchemy.hash(item.text("hash")),
            evmQuantity(item.text("blockNum")!!).toString().toLong(),
            evmAddress(item.text("from")!!),
            item.text("to")?.let(::evmAddress),
            erc20,
            contract?.text("value")?.let(::evmQuantity) ?: ExactInteger.ZERO,
            if (erc20) evmAddress(requireNotNull(contract?.text("address")) { "Token transfer without contract" }) else null,
            // Alchemy leaves decimals out for tokens it does not know; the sync reads them from the contract.
            if (erc20) contract?.text("decimal")?.let { evmQuantity(it).toString().toIntOrNull() }?.takeIf { it in 0..255 } else null,
            (item.text("asset") ?: "?").filter { it.isLetterOrDigit() || it in "._-" }.take(20).ifEmpty { "?" },
            raw,
        )
    }

    /** The saved transfers as the decoder's coin and token transfers, dated by [blocks]. */
    fun toLists(
        transfers: Collection<HyperEvmTransfer>,
        blocks: Map<Long, HyperEvmBlock>,
    ): Pair<List<EvmTransaction>, List<EvmTokenTransfer>> {
        val coins = mutableListOf<EvmTransaction>()
        val tokens = mutableListOf<EvmTokenTransfer>()
        transfers.sortedWith(compareBy({ it.blockNumber }, { it.uniqueId })).forEach { t ->
            val time = requireNotNull(blocks[t.blockNumber]) { "Block time not available" }.timestampMillis
            if (t.erc20) {
                tokens +=
                    EvmTokenTransfer(
                        t.hash,
                        t.blockNumber,
                        t.logIndex ?: 0,
                        time,
                        t.from,
                        t.to ?: Alchemy.ZERO_ADDRESS,
                        t.contract!!,
                        EvmTokenStandard.ERC20,
                        null,
                        t.value,
                        t.decimals,
                        t.symbol,
                        t.symbol,
                        flagged = false,
                    )
            } else {
                // A listed coin transfer moved value, so it succeeded; fee and position come from the receipt.
                coins += EvmTransaction(t.hash, t.blockNumber, null, time, t.from, t.to, t.value, ExactInteger.ZERO, success = true)
            }
        }
        return coins.distinctBy { it.hash } to tokens
    }

    /**
     * Token contracts Alchemy lists as held on HyperEVM, with their symbol, name and decimals where it knows them; a
     * partial answer fails, so tokens are never left out silently.
     */
    fun parseHeldTokens(payload: String): Map<String, Triple<String, String, Int?>> {
        val root = json.parseToJsonElement(payload).jsonObject
        require(
            (root["error"] as? JsonObject)?.get("partialErrors") == null && root["data"] != null,
        ) { "Alchemy could not list held tokens" }
        return root["data"]!!
            .jsonObject["tokens"]!!
            .jsonArray
            .mapNotNull { element ->
                val item = element.jsonObject
                val contract = item.text("tokenAddress")?.let(::evmAddress) ?: return@mapNotNull null
                if (item.text("network") != Alchemy.network(CHAIN)!!.slug) return@mapNotNull null
                val meta = item["tokenMetadata"] as? JsonObject
                val symbol = (meta?.text("symbol") ?: "?").filter { it.isLetterOrDigit() || it in "._-" }.take(20).ifEmpty { "?" }
                val name = Alchemy.cleanLabel(meta?.text("name"), symbol, 100)
                contract to Triple(symbol, name, meta?.text("decimals")?.toIntOrNull()?.takeIf { it in 0..255 })
            }.toMap()
    }

    /** A batch of block headers. */
    fun blocksBody(numbers: List<Long>): String = batch(numbers.map { "eth_getBlockByNumber" to listOf(hex(it), "false") })

    fun parseBlocks(
        payload: String,
        count: Int,
    ): List<HyperEvmBlock> =
        results(payload, count).map { result ->
            val block = requireNotNull(result as? JsonObject) { "Block not available" }
            HyperEvmBlock(
                evmQuantity(block.text("number")!!).toString().toLong(),
                evmQuantity(block.text("timestamp")!!).toString().toLong() * 1000,
                Alchemy.hash(block.text("hash")),
            )
        }

    /** HYPE at [block] and each of [contracts]' `balanceOf(address)` at the same block, in one batch. */
    fun balancesBody(
        address: String,
        contracts: List<String>,
        block: Long,
    ): String {
        require(contracts.size < BATCH)
        val owner = evmAddress(address)
        return batch(
            listOf("eth_getBalance" to listOf(owner, hex(block))) +
                contracts.map { contract ->
                    "eth_call" to
                        listOf("""{"to":"${evmAddress(contract)}","data":"0x70a08231${owner.drop(2).padStart(64, '0')}"}""", hex(block))
                },
        )
    }

    /**
     * The native balance, then each of [count] − 1 contracts' balances, matched by reply ID; null for a contract whose
     * `balanceOf` failed, answered nothing (`0x`, as a call to an address without code does), or had no single reply:
     * only an encoded number is a balance. An unavailable native balance fails the whole check.
     */
    fun parseBalances(
        payload: String,
        count: Int,
    ): List<ExactInteger?> {
        val replies = byId(payload)
        return List(count) { index ->
            val answer = replies[index]?.singleOrNull()
            val text = (answer?.get("result") as? JsonPrimitive)?.content?.takeIf { answer["error"] == null }
            when {
                (text == null || text == "0x") && index == 0 -> throw IllegalStateException("Balance at this block is not available")
                text == null || text == "0x" -> null
                else -> runCatching { evmQuantity("0x" + text.removePrefix("0x").trimStart('0').ifEmpty { "0" }) }.getOrNull()
            }
        }
    }

    /** Each of [contracts]' `decimals()` at [block], in one batch. */
    fun decimalsBody(
        contracts: List<String>,
        block: Long,
    ): String {
        require(contracts.size in 1..BATCH)
        return batch(contracts.map { "eth_call" to listOf("""{"to":"${evmAddress(it)}","data":"0x313ce567"}""", hex(block)) })
    }

    /** Each requested contract's decimals, or null for a missing, ambiguous or unsuccessful reply. */
    fun parseDecimals(
        payload: String,
        count: Int,
    ): List<Int?> = parseDecimalAnswers(payload, count).map { (it as? TokenDecimals.Known)?.decimals }

    /** Each requested contract's `decimals()` answer, matched to the request by its JSON-RPC ID. */
    fun parseDecimalAnswers(
        payload: String,
        count: Int,
    ): List<TokenDecimals> {
        val replies = byId(payload)
        return List(count) { index ->
            val answer = replies[index]?.singleOrNull() ?: return@List TokenDecimals.Unavailable
            val error = answer["error"] as? JsonObject
            val value = (answer["result"] as? JsonPrimitive)?.takeIf { it.isString }?.content
            when {
                error != null -> {
                    // Geth-style nodes answer a revert with code 3, others name it in the message.
                    val reverted = error.text("code") == "3" || error.text("message").orEmpty().contains("revert", ignoreCase = true)
                    if (reverted) TokenDecimals.Absent else TokenDecimals.Unavailable
                }
                value == null || !value.startsWith("0x") -> TokenDecimals.Unavailable
                else ->
                    value
                        .takeIf { it.length > 2 }
                        ?.let { runCatching { evmQuantity("0x" + it.removePrefix("0x").trimStart('0').ifEmpty { "0" }) }.getOrNull() }
                        ?.toString()
                        ?.toIntOrNull()
                        ?.takeIf { it in 0..255 }
                        ?.let { TokenDecimals.Known(it) } ?: TokenDecimals.Absent
            }
        }
    }

    /** System transactions of [blocks], one request each in a batch. */
    fun systemBody(blocks: List<Long>): String {
        require(blocks.size in 1..BATCH)
        return batch(blocks.map { SYSTEM_METHOD to listOf(hex(it)) })
    }

    fun parseSystem(
        payload: String,
        blocks: List<Long>,
    ): Map<Long, List<HyperEvmSystemTransaction>> =
        results(payload, blocks.size)
            .mapIndexed { index, result ->
                blocks[index] to
                    (result as? JsonArray ?: throw IllegalStateException("System transactions not available")).map { element ->
                        val tx = element.jsonObject
                        HyperEvmSystemTransaction(
                            evmAddress(tx.text("from")!!),
                            tx.text("to")?.let(::evmAddress),
                            evmQuantity(tx.text("value") ?: "0x0"),
                            (tx.text("input") ?: "0x").lowercase(),
                        )
                    }
            }.toMap()

    /**
     * Whether one of its block's system transactions makes [credit] to [address]: HYPE paid by the HYPE system address,
     * or a token `transfer(address, amount)` the token's system address called on its contract. Hashes are not compared:
     * providers hash system transactions differently.
     */
    fun confirms(
        credit: HyperEvmTransfer,
        address: String,
        system: List<HyperEvmSystemTransaction>,
    ): Boolean =
        system.any { tx ->
            tx.from == credit.from &&
                if (credit.erc20) {
                    tx.to == credit.contract &&
                        tx.input.length == 2 + 8 + 128 &&
                        tx.input.startsWith("0xa9059cbb" + address.drop(2).padStart(64, '0')) &&
                        evmQuantity(
                            "0x" +
                                tx.input
                                    .takeLast(64)
                                    .trimStart('0')
                                    .ifEmpty { "0" },
                        ) == credit.value
                } else {
                    tx.to == address && tx.value == credit.value
                }
        }

    private fun hex(value: Long) = "0x" + value.toString(16)

    private fun batch(calls: List<Pair<String, List<String>>>): String =
        buildJsonArray {
            calls.forEachIndexed { index, (method, params) ->
                add(
                    buildJsonObject {
                        put("jsonrpc", "2.0")
                        put("id", index)
                        put("method", method)
                        put(
                            "params",
                            buildJsonArray {
                                params.forEach { param ->
                                    if (param.startsWith("{")) {
                                        add(json.parseToJsonElement(param))
                                    } else if (param == "false") {
                                        add(JsonPrimitive(false))
                                    } else {
                                        add(JsonPrimitive(param))
                                    }
                                }
                            },
                        )
                    },
                )
            }
        }.toString()

    /** The results of a batch in request order; an error in any answer fails it. */

    /** Replies by their request ID; a missing or repeated ID never shifts another request's answer. */
    private fun byId(payload: String): Map<Int?, List<JsonObject>> =
        json
            .parseToJsonElement(payload)
            .jsonArray
            .mapNotNull { it as? JsonObject }
            .groupBy { it.text("id")?.toIntOrNull() }

    /** The result of each of [count] requests, by ID; an error, a missing or a repeated reply fails them all. */
    private fun results(
        payload: String,
        count: Int,
    ): List<kotlinx.serialization.json.JsonElement?> {
        val replies = byId(payload)
        return List(count) { index ->
            val answer = replies[index]?.singleOrNull() ?: throw IllegalStateException("HyperEVM reply incomplete")
            require(answer["error"] == null) { "HyperEVM request failed" }
            answer["result"]
        }
    }

    private fun JsonObject.text(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content
}
