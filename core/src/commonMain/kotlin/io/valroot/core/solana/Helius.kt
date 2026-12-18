package io.valroot.core.solana

import io.valroot.core.model.ExactInteger
import io.valroot.core.model.parseBounded
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/** One page of an address's history, oldest first, with the token that continues it (null at the end). */
data class SolanaHistoryPage(
    val entries: List<JsonObject>,
    val paginationToken: String?,
    val blocked: Boolean = false,
)

/** An account as the chain holds it: lamports, and for a token account its mint, owner and raw amount. */
data class SolanaChainAccount(
    val lamports: ExactInteger,
    val mint: String? = null,
    val owner: String? = null,
    val amount: ExactInteger? = null,
    val stake: SolanaStakeAccount? = null,
)

/** Accounts read in one request, all at its context [slot]; a null value is an account that does not exist. */
data class SolanaAccountBatch(
    val slot: Long,
    val accounts: Map<String, SolanaChainAccount?>,
)

/** How a mint is classified from its token-standard metadata. */
enum class SolanaMintKind {
    FUNGIBLE,
    NFT,

    /** No recognizable metadata: tracked as fungible, asked again later. */
    UNKNOWN,
}

data class SolanaMintInfo(
    val mint: String,
    val kind: SolanaMintKind,
    val symbol: String?,
    val name: String?,
)

/**
 * Helius's Solana mainnet JSON-RPC (including its `getTransactionsForAddress` history and the DAS `getAssetBatch`
 * method). Bodies are built here and only these methods are sent: the transport rejects any other.
 */
object Helius {
    const val URL = "https://mainnet.helius-rpc.com/"
    const val PAGE_SIZE = 100
    const val ACCOUNT_BATCH = 100
    const val ASSET_BATCH = 1000

    const val HISTORY = "getTransactionsForAddress"
    const val SLOT = "getSlot"
    const val ACCOUNTS = "getMultipleAccounts"
    const val TOKEN_ACCOUNTS = "getTokenAccountsByOwner"
    const val ASSETS = "getAssetBatch"
    const val BLOCK_TIME = "getBlockTime"
    const val SIGNATURES = "getSignaturesForAddress"
    const val TRANSACTION = "getTransaction"
    const val BLOCK = "getBlock"
    const val PROGRAM_ACCOUNTS = "getProgramAccounts"
    const val INFLATION_REWARD = "getInflationReward"
    const val EPOCH_INFO = "getEpochInfo"
    const val EPOCH_SCHEDULE = "getEpochSchedule"
    val METHODS =
        setOf(
            HISTORY,
            SLOT,
            ACCOUNTS,
            TOKEN_ACCOUNTS,
            ASSETS,
            BLOCK_TIME,
            SIGNATURES,
            TRANSACTION,
            BLOCK,
            PROGRAM_ACCOUNTS,
            INFLATION_REWARD,
            EPOCH_INFO,
            EPOCH_SCHEDULE,
        )

    fun stakeAccountsBody(
        wallet: String,
        withdrawer: Boolean,
    ): String =
        request(PROGRAM_ACCOUNTS) {
            require(SolanaIds.isAddress(wallet))
            add(JsonPrimitive("Stake11111111111111111111111111111111111111"))
            add(
                buildJsonObject {
                    put("encoding", "jsonParsed")
                    put("commitment", "finalized")
                    put("withContext", true)
                    putJsonArray("filters") {
                        add(buildJsonObject { put("dataSize", 200) })
                        add(
                            buildJsonObject {
                                putJsonObject("memcmp") {
                                    put("offset", if (withdrawer) 44 else 12)
                                    put("bytes", wallet)
                                }
                            },
                        )
                    }
                },
            )
        }

    fun parseStakeAccounts(text: String): Map<String, SolanaChainAccount> =
        result(text).jsonObject.getValue("value").jsonArray.associate {
            val item = it.jsonObject
            item.getValue("pubkey").jsonPrimitive.content to account(item.getValue("account").jsonObject)
        }

    fun epochInfoBody(): String = request(EPOCH_INFO) { add(buildJsonObject { put("commitment", "finalized") }) }

    fun parseEpoch(text: String): Long =
        result(text)
            .jsonObject
            .getValue("epoch")
            .jsonPrimitive.content
            .toLong()

    fun epochScheduleBody(): String = request(EPOCH_SCHEDULE) {}

    fun parseEpochSchedule(text: String): SolanaEpochSchedule =
        result(text).jsonObject.let {
            SolanaEpochSchedule(
                it
                    .getValue("slotsPerEpoch")
                    .jsonPrimitive.content
                    .toLong(),
                it
                    .getValue("firstNormalEpoch")
                    .jsonPrimitive.content
                    .toLong(),
                it
                    .getValue("firstNormalSlot")
                    .jsonPrimitive.content
                    .toLong(),
            )
        }

    fun inflationRewardBody(
        addresses: List<String>,
        epoch: Long,
    ): String =
        request(INFLATION_REWARD) {
            require(addresses.size in 1..ACCOUNT_BATCH && addresses.all(SolanaIds::isAddress))
            add(buildJsonArray { addresses.forEach { add(JsonPrimitive(it)) } })
            add(
                buildJsonObject {
                    put("epoch", epoch)
                    put("commitment", "finalized")
                },
            )
        }

    fun parseRewards(
        text: String,
        addresses: List<String>,
        epoch: Long,
        currentEpoch: Long,
    ): List<SolanaStakeReward> {
        val values = result(text).jsonArray
        require(values.size == addresses.size)
        return addresses.zip(values).map { (address, value) ->
            when (value) {
                JsonNull -> SolanaStakeRewards.absent(address, epoch, currentEpoch)
                is JsonObject -> {
                    val returnedEpoch = (value["epoch"] as? JsonPrimitive)?.content?.toLongOrNull()
                    val slot = (value["effectiveSlot"] as? JsonPrimitive)?.content?.toLongOrNull()
                    val lamports = (value["amount"] as? JsonPrimitive)?.content?.toULongOrNull()
                    if (returnedEpoch == epoch && slot != null && slot >= 0 && lamports != null) {
                        SolanaStakeReward(address, epoch, SolanaRewardState.RECORDED, ExactInteger.parse(lamports.toString()), slot)
                    } else {
                        SolanaStakeReward(address, epoch, SolanaRewardState.TEMPORARILY_UNAVAILABLE)
                    }
                }
                else -> SolanaStakeReward(address, epoch, SolanaRewardState.TEMPORARILY_UNAVAILABLE)
            }
        }
    }

    fun signaturesBody(
        address: String,
        before: String?,
        until: String?,
    ): String =
        request(SIGNATURES) {
            require(SolanaIds.isAddress(address))
            add(JsonPrimitive(address))
            add(
                buildJsonObject {
                    put("commitment", "finalized")
                    put("limit", PAGE_SIZE)
                    before?.let { put("before", it) }
                    until?.let { put("until", it) }
                },
            )
        }

    fun transactionBody(signature: String): String =
        request(TRANSACTION) {
            add(JsonPrimitive(signature))
            add(
                buildJsonObject {
                    put("encoding", "jsonParsed")
                    put("commitment", "finalized")
                    put("maxSupportedTransactionVersion", 1)
                },
            )
        }

    fun blockBody(slot: Long): String =
        request(BLOCK) {
            add(JsonPrimitive(slot))
            add(
                buildJsonObject {
                    put("transactionDetails", "signatures")
                    put("rewards", false)
                    put("commitment", "finalized")
                    put("maxSupportedTransactionVersion", 1)
                },
            )
        }

    fun parseSignatures(text: String): List<Pair<String, Long>> =
        result(text).jsonArray.map {
            it.jsonObject.let { item ->
                item.getValue("signature").jsonPrimitive.content to
                    item
                        .getValue("slot")
                        .jsonPrimitive.content
                        .toLong()
            }
        }

    fun parseTransaction(text: String): JsonObject = result(text).jsonObject

    fun parseBlockSignatures(text: String): List<String> =
        result(text)
            .jsonObject
            .getValue("signatures")
            .jsonArray
            .map { it.jsonPrimitive.content }

    /** The address's finalized transactions oldest first, with token-account activity and every instruction parsed. */
    fun historyBody(
        address: String,
        paginationToken: String?,
        maxSlot: Long? = null,
        minSlot: Long? = null,
    ): String {
        require(SolanaIds.isAddress(address)) { "Invalid Solana address" }
        return request(HISTORY) {
            add(JsonPrimitive(address))
            add(
                buildJsonObject {
                    put("transactionDetails", "full")
                    put("encoding", "jsonParsed")
                    put("sortOrder", "asc")
                    put("limit", PAGE_SIZE)
                    put("commitment", "finalized")
                    put("maxSupportedTransactionVersion", 1)
                    putJsonObject("filters") {
                        put("tokenAccounts", "balanceChanged")
                        if (maxSlot != null || minSlot != null) {
                            putJsonObject("slot") {
                                maxSlot?.let { put("lte", it) }
                                minSlot?.let { put("gt", it) }
                            }
                        }
                    }
                    paginationToken?.let { put("paginationToken", it) }
                },
            )
        }
    }

    fun slotBody(): String = request(SLOT) { add(buildJsonObject { put("commitment", "finalized") }) }

    fun blockTimeBody(slot: Long): String {
        require(slot >= 0) { "Invalid slot" }
        return request(BLOCK_TIME) { add(JsonPrimitive(slot)) }
    }

    /** A block's time in milliseconds, or null when the node has none for it. */
    fun parseBlockTime(text: String): Long? {
        val response =
            runCatching { Json.parseBounded(text).jsonObject }.getOrNull()
                ?: throw IllegalStateException("Helius returned an unreadable response.")
        (response["error"] as? JsonObject)?.let { error ->
            throw HeliusRpcException((error["code"] as? JsonPrimitive)?.content?.toIntOrNull())
        }
        return (response["result"] as? JsonPrimitive)
            ?.takeIf { it !is JsonNull }
            ?.content
            ?.toLong()
            ?.times(1000)
    }

    fun accountsBody(addresses: List<String>): String {
        require(addresses.size in 1..ACCOUNT_BATCH && addresses.all(SolanaIds::isAddress)) { "Invalid account batch" }
        return request(ACCOUNTS) {
            add(buildJsonArray { addresses.forEach { add(JsonPrimitive(it)) } })
            add(
                buildJsonObject {
                    put("encoding", "jsonParsed")
                    put("commitment", "finalized")
                },
            )
        }
    }

    fun tokenAccountsBody(
        owner: String,
        programId: String,
    ): String {
        require(SolanaIds.isAddress(owner) && programId in SolanaOwnership.TOKEN_PROGRAM_IDS) { "Invalid token account request" }
        return request(TOKEN_ACCOUNTS) {
            add(JsonPrimitive(owner))
            add(buildJsonObject { put("programId", programId) })
            add(
                buildJsonObject {
                    put("encoding", "jsonParsed")
                    put("commitment", "finalized")
                },
            )
        }
    }

    fun assetsBody(mints: List<String>): String {
        require(mints.size in 1..ASSET_BATCH && mints.all(SolanaIds::isAddress)) { "Invalid asset batch" }
        return buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", ASSETS)
            putJsonObject("params") { putJsonArray("ids") { mints.forEach { add(JsonPrimitive(it)) } } }
        }.toString()
    }

    /** The method of a request body, or null when the body is not a single JSON-RPC request. */
    fun methodOf(body: String): String? =
        runCatching {
            (Json.parseBounded(body).jsonObject["method"] as? JsonPrimitive)?.content
        }.getOrNull()

    fun parseHistory(text: String): SolanaHistoryPage {
        val result = result(text).jsonObject
        return SolanaHistoryPage(
            result.getValue("data").jsonArray.map { it.jsonObject },
            (result["paginationToken"] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content,
        )
    }

    fun parseSlot(text: String): Long = result(text).jsonPrimitive.content.toLong()

    fun parseAccounts(
        text: String,
        addresses: List<String>,
    ): SolanaAccountBatch {
        val result = result(text).jsonObject
        val values = result.getValue("value").jsonArray
        require(values.size == addresses.size) { "Helius returned a different number of accounts" }
        return SolanaAccountBatch(
            contextSlot(result),
            addresses.zip(values).associate { (address, value) -> address to (value as? JsonObject)?.let(::account) },
        )
    }

    /** Token accounts the owner holds now, by address; the context slot is only for discovery, never for comparison. */
    fun parseTokenAccounts(text: String): Map<String, SolanaChainAccount> =
        result(text)
            .jsonObject
            .getValue("value")
            .jsonArray
            .associate { entry ->
                val item = entry.jsonObject
                item.getValue("pubkey").jsonPrimitive.content to account(item.getValue("account").jsonObject)
            }

    /** Classifies mints by their recognized token standard; mints Helius does not know are [SolanaMintKind.UNKNOWN]. */
    fun parseAssets(
        text: String,
        mints: List<String>,
    ): List<SolanaMintInfo> {
        val found =
            result(text)
                .jsonArray
                .mapNotNull { it as? JsonObject }
                .associateBy { (it["id"] as? JsonPrimitive)?.content }
        return mints.map { mint ->
            val asset = found[mint] ?: return@map SolanaMintInfo(mint, SolanaMintKind.UNKNOWN, null, null)
            val metadata = (asset["content"] as? JsonObject)?.get("metadata") as? JsonObject
            val tokenInfo = asset["token_info"] as? JsonObject

            fun text(
                from: JsonObject?,
                key: String,
            ) = (from?.get(key) as? JsonPrimitive)
                ?.takeIf { it !is JsonNull }
                ?.content
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
            val kind =
                when ((asset["interface"] as? JsonPrimitive)?.content) {
                    in FUNGIBLE_INTERFACES -> SolanaMintKind.FUNGIBLE
                    in NFT_INTERFACES -> SolanaMintKind.NFT
                    else -> SolanaMintKind.UNKNOWN
                }
            SolanaMintInfo(
                mint,
                kind,
                (text(tokenInfo, "symbol") ?: text(metadata, "symbol"))?.take(MAX_SYMBOL),
                text(metadata, "name")?.take(MAX_NAME),
            )
        }
    }

    private val FUNGIBLE_INTERFACES = setOf("FungibleToken", "FungibleAsset")
    private val NFT_INTERFACES = setOf("V1_NFT", "V1_PRINT", "V2_NFT", "LEGACY_NFT", "ProgrammableNFT", "MplCoreAsset", "MplCoreCollection")
    private const val MAX_SYMBOL = 20
    private const val MAX_NAME = 80

    private fun account(value: JsonObject): SolanaChainAccount {
        val lamports = ExactInteger.parse(value.getValue("lamports").jsonPrimitive.content)
        val parsed = ((value["data"] as? JsonObject)?.get("parsed") as? JsonObject)
        val info = parsed?.takeIf { (it["type"] as? JsonPrimitive)?.content == "account" }?.get("info") as? JsonObject
        val amount = (info?.get("tokenAmount") as? JsonObject)?.get("amount") as? JsonPrimitive
        val stakeInfo = parsed?.get("info") as? JsonObject
        val authorized = ((stakeInfo?.get("meta") as? JsonObject)?.get("authorized") as? JsonObject)
        val stake =
            authorized?.let {
                SolanaStakeAccount(it.getValue("staker").jsonPrimitive.content, it.getValue("withdrawer").jsonPrimitive.content)
            }
        return SolanaChainAccount(
            lamports,
            (info?.get("mint") as? JsonPrimitive)?.content,
            (info?.get("owner") as? JsonPrimitive)?.content,
            amount?.content?.let(ExactInteger::parse),
            stake,
        )
    }

    private fun contextSlot(result: JsonObject): Long =
        result
            .getValue("context")
            .jsonObject
            .getValue("slot")
            .jsonPrimitive.content
            .toLong()

    /** The result of a JSON-RPC response; an error response throws with its code only, never echoing the request. */
    private fun result(text: String): JsonElement {
        val response =
            runCatching { Json.parseBounded(text).jsonObject }.getOrNull()
                ?: throw IllegalStateException("Helius returned an unreadable response.")
        (response["error"] as? JsonObject)?.let { error ->
            val code = (error["code"] as? JsonPrimitive)?.content
            throw HeliusRpcException(code?.toIntOrNull())
        }
        return response["result"]?.takeIf { it !is JsonNull } ?: throw IllegalStateException("Helius returned no result.")
    }

    private fun request(
        method: String,
        params: kotlinx.serialization.json.JsonArrayBuilder.() -> Unit,
    ): String =
        buildJsonObject {
            put("jsonrpc", "2.0")
            put("id", 1)
            put("method", method)
            put("params", buildJsonArray(params))
        }.toString()
}

/** Credential-safe RPC failure; only explicit method/permission refusals permit the history fallback. */
class HeliusRpcException(
    val code: Int?,
) : IllegalStateException("Helius could not answer (error ${code ?: "unknown"}).") {
    val historyRefused: Boolean get() = code in setOf(-32601, 403)
}
