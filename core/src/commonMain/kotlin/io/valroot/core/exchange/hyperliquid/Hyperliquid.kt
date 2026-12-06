package io.valroot.core.exchange.hyperliquid

import io.valroot.core.evm.evmAddress
import io.valroot.core.exchange.ExchangeApiException
import io.valroot.core.model.ExactDecimal
import io.valroot.core.model.parseBounded
import io.valroot.core.storage.sha256
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/** One read request to Hyperliquid's info endpoint: its `type` and the JSON body sent. */
data class HyperliquidRequest(
    val type: String,
    val body: String,
) {
    init {
        require(type in Hyperliquid.TYPES) { "Unsupported Hyperliquid request" }
    }
}

/** An error answer from Hyperliquid, by HTTP status. Only rate limits and server failures are recognized. */
class HyperliquidException(
    code: Int,
    message: String,
) : ExchangeApiException(code, message) {
    override val rateLimited: Boolean get() = code == 429
    override val invalidKey: Boolean get() = false
    override val clockSkew: Boolean get() = false
    override val serverError: Boolean get() = code >= 500 || code == -1
}

/** What an address is on Hyperliquid, from `userRole`. */
enum class HyperliquidRole { USER, SUB_ACCOUNT, AGENT, VAULT, MISSING, UNKNOWN }

/**
 * How an account's spot and perpetual balances relate, from `userAbstraction`. Only [STANDARD] keeps them apart, so
 * only there do spot balances describe spot holdings alone.
 */
enum class HyperliquidMode(
    val label: String,
) {
    STANDARD("Standard"),
    UNIFIED("Unified account"),
    PORTFOLIO_MARGIN("Portfolio margin"),
    UNKNOWN("Unknown"),
    ;

    /** Unified and portfolio-margin accounts pool collateral with perpetuals in their spot balances. */
    val pooled: Boolean get() = this == UNIFIED || this == PORTFOLIO_MARGIN
}

/** The first perp DEX's account value and its open positions' unrealized profit or loss, in USDC. */
data class HyperliquidPerpState(
    val accountValue: ExactDecimal,
    val unrealizedPnl: ExactDecimal,
)

/** A HyperCore spot token: its index, name, on-chain token ID, wei decimals and linked HyperEVM contract. */
data class HyperliquidToken(
    val index: Int,
    val name: String,
    val tokenId: String,
    val weiDecimals: Int,
    val evmContract: String?,
)

/** A HyperCore spot market: its fill name (`PURR/USDC` or `@<index>`), base and quote token indexes. */
data class HyperliquidPair(
    val name: String,
    val base: Int,
    val quote: Int,
)

data class HyperliquidSpotMeta(
    val tokens: List<HyperliquidToken>,
    val pairs: List<HyperliquidPair>,
) {
    private val byIndex = tokens.associateBy { it.index }

    fun token(index: Int): HyperliquidToken? = byIndex[index]

    /** Each market's fill name with its base and quote token names; markets with an unknown token are left out. */
    fun pairNames(): Map<String, Pair<String, String>> =
        pairs
            .mapNotNull { pair ->
                val base = byIndex[pair.base] ?: return@mapNotNull null
                val quote = byIndex[pair.quote] ?: return@mapNotNull null
                pair.name to (base.name to quote.name)
            }.toMap()
}

/** One spot balance; [pooled] when the entry carries margin fields (`ltv`, `supplied`, `spotHold`). */
data class HyperliquidBalance(
    val coin: String,
    val token: Int?,
    val total: ExactDecimal,
    val pooled: Boolean,
)

/** One fill as Hyperliquid lists it, with its JSON kept for the saved record. */
data class HyperliquidFill(
    val coin: String,
    val tid: String,
    val side: String,
    val px: ExactDecimal,
    val sz: ExactDecimal,
    val fee: ExactDecimal,
    val feeToken: String,
    val atMillis: Long,
    val hash: String,
    val raw: String,
    /** The account's position in the fill's base token before it, which chains fills of one moment in execution order. */
    val startPosition: ExactDecimal? = null,
    val dustConversion: Boolean = false,
    internal val savedKey: String? = null,
) {
    /** Spot markets are named `BASE/QUOTE` or `@<index>`; perpetuals never contain `/` or start with `@`. */
    val spot: Boolean get() = coin.startsWith("@") || '/' in coin

    /** Market, trade ID and side identify an ordinary fill, even in a self-trade. */
    internal val tradeKey: String get() = "$coin:$tid:$side"

    /** Spot dust conversions reuse IDs. Time and the fill's amounts distinguish the conversions. */
    val key: String =
        savedKey ?: if (spot && dustConversion) {
            val evidence =
                listOf(px, sz, fee, startPosition).joinToString("|") { amount ->
                    val text = amount?.toString().orEmpty()
                    if ('.' in text) text.trimEnd('0').trimEnd('.') else text
                }
            "$tradeKey:dust:$atMillis:${sha256("$evidence|$feeToken").take(24)}"
        } else {
            tradeKey
        }

    val buy: Boolean get() = side == "B"
}

/** One non-funding ledger update, with its delta's JSON kept as received. */
data class HyperliquidLedgerEntry(
    val atMillis: Long,
    val hash: String,
    val type: String,
    val delta: JsonObject,
    val raw: String,
)

/**
 * Hyperliquid's public info API: request bodies, the allowlist of request types, and parsers. Every request is a
 * POST of a JSON body to [URL]; nothing is signed, and the account is named by its address.
 */
object Hyperliquid {
    const val URL = "https://api.hyperliquid.xyz/info"

    /** Request types Valroot sends; the transport refuses any other. */
    val TYPES =
        setOf(
            "userRole",
            "userAbstraction",
            "clearinghouseState",
            "spotMeta",
            "spotClearinghouseState",
            "userFillsByTime",
            "userNonFundingLedgerUpdates",
            "userFunding",
            "frontendOpenOrders",
            "historicalOrders",
            "candleSnapshot",
        )

    /** Most fills one `userFillsByTime` answer holds. */
    const val FILL_PAGE = 2000

    /** Hyperliquid keeps an account's 10,000 most recent fills; older ones cannot be read. */
    const val FILL_RETENTION = 10_000

    /**
     * Hyperliquid documents 500 elements per time-range answer and 2000 for fills; any answer this long may have been
     * cut, so reading continues from its last moment.
     */
    const val SATURATED = 500

    /** Hyperliquid lists an account's 2,000 most recent orders; older ones cannot be read. */
    const val ORDER_RETENTION = 2000

    private val json = Json { ignoreUnknownKeys = true }

    private fun request(
        type: String,
        fields: Map<String, Any> = emptyMap(),
    ) = HyperliquidRequest(
        type,
        buildJsonObject {
            put("type", type)
            fields.forEach { (name, value) ->
                when (value) {
                    is String -> put(name, value)
                    is Long -> put(name, value)
                    is Boolean -> put(name, value)
                    else -> error("Unsupported field")
                }
            }
        }.toString(),
    )

    /** Public perpetual trade candles; provider close timestamps are inclusive. */
    fun candles(
        coin: String,
        interval: String,
        from: Long,
        to: Long,
    ): HyperliquidRequest =
        HyperliquidRequest(
            "candleSnapshot",
            buildJsonObject {
                put("type", "candleSnapshot")
                put(
                    "req",
                    buildJsonObject {
                        put("coin", coin)
                        put("interval", interval)
                        put("startTime", from)
                        put("endTime", to)
                    },
                )
            }.toString(),
        )

    fun role(user: String) = request("userRole", mapOf("user" to evmAddress(user)))

    fun abstraction(user: String) = request("userAbstraction", mapOf("user" to evmAddress(user)))

    fun perpState(user: String) = request("clearinghouseState", mapOf("user" to evmAddress(user)))

    fun spotMeta() = request("spotMeta")

    fun spotState(user: String) = request("spotClearinghouseState", mapOf("user" to evmAddress(user)))

    /** Fills from [from] to [to], both inclusive, oldest first; partial fills are kept apart. */
    fun fills(
        user: String,
        from: Long,
        to: Long,
    ): HyperliquidRequest {
        require(from in 0..to)
        return request(
            "userFillsByTime",
            mapOf("user" to evmAddress(user), "startTime" to from, "endTime" to to, "aggregateByTime" to false),
        )
    }

    /** Non-funding ledger updates from [from] to [to], both inclusive, oldest first. */
    fun ledger(
        user: String,
        from: Long,
        to: Long,
    ): HyperliquidRequest {
        require(from in 0..to)
        return request("userNonFundingLedgerUpdates", mapOf("user" to evmAddress(user), "startTime" to from, "endTime" to to))
    }

    /** Funding payments of perp positions from [from] to [to], both inclusive, oldest first. */
    fun funding(
        user: String,
        from: Long,
        to: Long,
    ): HyperliquidRequest {
        require(from in 0..to)
        return request("userFunding", mapOf("user" to evmAddress(user), "startTime" to from, "endTime" to to))
    }

    /** The account's working orders, spot and perp. */
    fun openOrders(user: String) = request("frontendOpenOrders", mapOf("user" to evmAddress(user)))

    /** The account's most recent orders ([ORDER_RETENTION] at most), with their final status. */
    fun historicalOrders(user: String) = request("historicalOrders", mapOf("user" to evmAddress(user)))

    /** A response as JSON; an object with an `error` field or a non-JSON answer throws. */
    fun body(payload: String): JsonElement {
        val root =
            try {
                json.parseBounded(payload)
            } catch (_: Exception) {
                throw HyperliquidException(-1, "Hyperliquid returned an unreadable answer")
            }
        if (root is JsonObject && root["error"] != null) throw HyperliquidException(400, "Hyperliquid refused the request")
        return root
    }

    fun parseRole(payload: String): HyperliquidRole =
        when ((body(payload) as? JsonObject)?.text("role")) {
            "user" -> HyperliquidRole.USER
            "subAccount" -> HyperliquidRole.SUB_ACCOUNT
            "agent" -> HyperliquidRole.AGENT
            "vault" -> HyperliquidRole.VAULT
            "missing" -> HyperliquidRole.MISSING
            else -> HyperliquidRole.UNKNOWN
        }

    /** The account's abstraction setting as Hyperliquid names it (`disabled`, `default`, `unifiedAccount`, …). */
    fun parseAbstraction(payload: String): String = ((body(payload) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: "").take(40)

    /** The perpetual account value of the first perp DEX; zero when the account holds nothing there. */
    fun parsePerpValue(payload: String): ExactDecimal = parsePerpState(payload).accountValue

    /** The first perp DEX's account value and the unrealized profit or loss of its open positions, in USDC. */
    fun parsePerpState(payload: String): HyperliquidPerpState {
        val root = body(payload) as JsonObject
        val value = decimal((root["marginSummary"] as? JsonObject)?.text("accountValue") ?: "0")
        val unrealized =
            (root["assetPositions"] as? JsonArray)
                .orEmpty()
                .mapNotNull {
                    ((it as? JsonObject)?.get("position") as? JsonObject)?.text("unrealizedPnl")?.takeIf { pnl ->
                        pnl.isNotBlank()
                    }
                }.fold(ExactDecimal.parse("0")) { sum, pnl -> sum + decimal(pnl) }
        return HyperliquidPerpState(value, unrealized)
    }

    /**
     * USDC the perp DEX adds to the account's value beyond its spot balances. A standard account keeps perps apart, so
     * all of their account value counts; pooled and unknown modes already hold the collateral in spot, so only the open
     * positions' unrealized profit or loss is added.
     */
    fun perpUsdc(
        mode: HyperliquidMode,
        state: HyperliquidPerpState,
    ): ExactDecimal = if (mode == HyperliquidMode.STANDARD) state.accountValue else state.unrealizedPnl

    /** The provider of HyperCore balances as Hyperliquid reports them, which stand for the account's current holdings. */
    val BALANCE_PROVIDER =
        io.valroot.core.model
            .ProviderId("hyperliquid-info")

    /**
     * The mode spot balances are read in. `disabled` is standard mode. `default` means the account never chose one;
     * Hyperliquid then keeps balances apart for some accounts and pools them for others, so it counts as standard
     * only when the first perp DEX holds value of its own ([perpValue]), which a pooled account never shows.
     */
    fun mode(
        abstraction: String,
        perpValue: ExactDecimal?,
    ): HyperliquidMode =
        when (abstraction) {
            "disabled" -> HyperliquidMode.STANDARD
            "unifiedAccount" -> HyperliquidMode.UNIFIED
            "portfolioMargin" -> HyperliquidMode.PORTFOLIO_MARGIN
            "default" -> if (perpValue != null && perpValue.coefficient.sign > 0) HyperliquidMode.STANDARD else HyperliquidMode.UNKNOWN
            else -> HyperliquidMode.UNKNOWN
        }

    fun parseSpotMeta(payload: String): HyperliquidSpotMeta {
        val root = body(payload) as JsonObject
        val tokens =
            root["tokens"]!!.jsonArray.map { element ->
                val o = element.jsonObject
                val name = o.text("name")
                val tokenId = o.text("tokenId").lowercase()
                require(name.isNotBlank() && name.length <= 40 && TOKEN_ID.matches(tokenId)) { "Unexpected token from Hyperliquid" }
                HyperliquidToken(
                    o.text("index").toInt(),
                    name,
                    tokenId,
                    o.text("weiDecimals").toInt(),
                    ((o["evmContract"] as? JsonObject)?.text("address"))?.lowercase()?.takeIf { it.matches(EVM_CONTRACT) },
                )
            }
        val pairs =
            root["universe"]!!.jsonArray.map { element ->
                val o = element.jsonObject
                val sides = o["tokens"]!!.jsonArray.map { (it as JsonPrimitive).content.toInt() }
                require(sides.size == 2) { "Unexpected market from Hyperliquid" }
                HyperliquidPair(o.text("name"), sides[0], sides[1])
            }
        return HyperliquidSpotMeta(tokens, pairs)
    }

    fun parseSpotBalances(payload: String): List<HyperliquidBalance> =
        ((body(payload) as JsonObject)["balances"] as? JsonArray).orEmpty().map { element ->
            val o = element.jsonObject
            HyperliquidBalance(
                o.text("coin"),
                o.text("token").toIntOrNull(),
                decimal(o.text("total")),
                o["ltv"] != null || o["supplied"] != null || o["spotHold"] != null,
            )
        }

    fun parseFills(payload: String): List<HyperliquidFill> =
        (body(payload) as JsonArray).map { element ->
            val o = element.jsonObject
            HyperliquidFill(
                o.text("coin"),
                o.text("tid").also { require(it.isNotBlank() && it.length <= 40) { "Unexpected fill from Hyperliquid" } },
                o.text("side").also { require(it == "B" || it == "A") { "Unexpected fill from Hyperliquid" } },
                decimal(o.text("px")),
                decimal(o.text("sz")),
                decimal(o.text("fee").ifBlank { "0" }),
                o.text("feeToken"),
                o.text("time").toLong(),
                o.text("hash"),
                o.toString(),
                runCatching { decimal(o.text("startPosition")) }.getOrNull(),
                o.text("dir") == "Spot Dust Conversion",
            )
        }

    fun parseLedger(payload: String): List<HyperliquidLedgerEntry> =
        (body(payload) as JsonArray).map { element ->
            val o = element.jsonObject
            val delta = o["delta"] as? JsonObject ?: JsonObject(emptyMap())
            HyperliquidLedgerEntry(o.text("time").toLong(), o.text("hash"), delta.text("type"), delta, o.toString())
        }

    /** A saved record's JSON. */
    fun row(raw: String): JsonObject = json.parseBounded(raw).jsonObject

    /** A decimal as Hyperliquid writes it, sometimes with surrounding spaces. */
    fun decimal(text: String): ExactDecimal = ExactDecimal.parse(text.trim())

    internal fun JsonObject.text(key: String): String =
        (this[key] as? JsonPrimitive)?.takeIf { it !is kotlinx.serialization.json.JsonNull }?.content.orEmpty()

    private val TOKEN_ID = Regex("0x[0-9a-f]{32}")
    private val EVM_CONTRACT = Regex("0x[0-9a-f]{40}")
}
