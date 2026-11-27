package io.valroot.core.exchange.bybit

import io.valroot.core.exchange.ExchangeKind
import io.valroot.core.exchange.ExchangeRow
import io.valroot.core.futures.FuturesClosedPosition
import io.valroot.core.futures.FuturesFill
import io.valroot.core.futures.FuturesOrder
import io.valroot.core.futures.FuturesPosition
import io.valroot.core.futures.FuturesProduct
import io.valroot.core.futures.FuturesRecord
import io.valroot.core.futures.FuturesSide
import io.valroot.core.futures.imports.BybitFuturesRows
import io.valroot.core.futures.imports.BybitLogLine
import io.valroot.core.futures.imports.FuturesImports
import io.valroot.core.model.ExactDecimal
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject

/**
 * Bybit linear and inverse contracts through V5 reads: positions and working orders (per settlement coin for linear
 * contracts), executions, closed P&L and order history in 7-day windows, and the derivative entries of the Unified
 * account's transaction log as the futures ledger.
 */
internal object BybitFutures {
    /** Where positions and working orders are listed: linear contracts by settlement coin, inverse contracts at once. */
    val SCOPES = listOf("linear" to "USDT", "linear" to "USDC", "inverse" to null)

    val CATEGORIES = listOf("linear", "inverse")

    /** The history streams, each read per category. */
    enum class History(
        val path: String,
        val label: String,
    ) {
        EXECUTIONS("/v5/execution/list", "Fills"),
        CLOSED("/v5/position/closed-pnl", "Closed positions"),
        ORDERS("/v5/order/history", "Order history"),
        ;

        fun stream(category: String) = "futures-${name.lowercase()}-$category"
    }

    fun positions(
        category: String,
        settleCoin: String?,
        cursor: String?,
    ) = BybitRequest("/v5/position/list", scope(category, settleCoin) + ("limit" to "200") + cursorOf(cursor))

    fun openOrders(
        category: String,
        settleCoin: String?,
        cursor: String?,
    ) = BybitRequest("/v5/order/realtime", scope(category, settleCoin) + ("limit" to "50") + cursorOf(cursor))

    fun history(
        history: History,
        category: String,
        fromMillis: Long,
        toMillis: Long,
        cursor: String?,
    ): BybitRequest {
        require(toMillis > fromMillis && toMillis - fromMillis <= Bybit.LOG_WINDOW_MILLIS)
        val limit = if (history == History.ORDERS) "50" else "100"
        return BybitRequest(
            history.path,
            listOf("category" to category, "startTime" to "$fromMillis", "endTime" to "$toMillis", "limit" to limit) + cursorOf(cursor),
        )
    }

    private fun scope(
        category: String,
        settleCoin: String?,
    ) = listOf("category" to category) + listOfNotNull(settleCoin?.let { "settleCoin" to it })

    private fun cursorOf(cursor: String?) = if (cursor.isNullOrEmpty()) emptyList() else listOf("cursor" to cursor)

    /**
     * A page's items and the cursor of the next page, null on the last: a page Bybit listed nothing on. A page whose
     * every entry [item] leaves out (funding executions) is not the last.
     */
    fun <T> page(
        payload: String,
        item: (JsonObject) -> T?,
    ): Pair<List<T>, String?> {
        val result = Bybit.result(payload)
        val list = (result["list"] as? JsonArray).orEmpty()
        return list.mapNotNull { item(it.jsonObject) } to result.text("nextPageCursor").takeIf { it.isNotEmpty() && list.isNotEmpty() }
    }

    private fun product(category: String) = if (category == "inverse") FuturesProduct.INVERSE else FuturesProduct.LINEAR

    /** An open position; a position without size is no position. */
    fun position(
        category: String,
        o: JsonObject,
    ): FuturesPosition? {
        val size = o.decimal("size")?.takeIf { it.coefficient.sign != 0 } ?: return null
        val symbol = o.text("symbol")
        return FuturesPosition(
            product(category),
            symbol,
            if (o.text("side") == "Sell") FuturesSide.SHORT else FuturesSide.LONG,
            size,
            o.decimal("avgPrice"),
            o.decimal("markPrice"),
            o.decimal("positionValue"),
            o.decimal("unrealisedPnl"),
            o.text("leverage").takeIf { it.isNotBlank() }?.let { "${it}x" },
            o.decimal("liqPrice"),
            o.decimal("positionIM"),
            BybitFuturesRows.settlement(symbol),
        )
    }

    fun order(
        category: String,
        working: Boolean,
        o: JsonObject,
    ): FuturesOrder {
        val id = o.text("orderId")
        return FuturesOrder(
            ExchangeKind.BYBIT,
            product(category),
            o.text("symbol"),
            "order:$id",
            o.millis("updatedTime") ?: o.millis("createdTime") ?: 0L,
            id,
            o.text("side"),
            o.text("orderType"),
            o.text("orderStatus"),
            o.decimal("price"),
            o.decimal("qty"),
            o.decimal("cumExecQty"),
            working,
            o.toString(),
        )
    }

    /** A trade execution; funding executions are left to the account log. */
    fun execution(
        category: String,
        o: JsonObject,
    ): FuturesFill? {
        if (o.text("execType").equals("Funding", ignoreCase = true)) return null
        val symbol = o.text("symbol")
        return FuturesFill(
            ExchangeKind.BYBIT,
            product(category),
            symbol,
            "trade:${o.text("execId")}",
            o.millis("execTime") ?: return null,
            o.text("side"),
            null,
            o.decimal("execPrice"),
            o.decimal("execQty"),
            o.decimal("execPnl"),
            o.decimal("execFee"),
            o.text("feeCurrency").ifBlank { BybitFuturesRows.settlement(symbol) },
            o.text("orderId").ifBlank { null },
            o.toString(),
        )
    }

    /** A closed position; Bybit names the closing order's side, so a sell closed a long. */
    fun closed(
        category: String,
        o: JsonObject,
    ): FuturesClosedPosition? {
        val symbol = o.text("symbol")
        val fees = listOfNotNull(o.decimal("openFee"), o.decimal("closeFee"))
        return FuturesClosedPosition(
            ExchangeKind.BYBIT,
            product(category),
            symbol,
            "closed:${o.text("orderId")}:0",
            o.millis("updatedTime") ?: o.millis("createdTime") ?: return null,
            if (o.text("side") == "Sell") FuturesSide.LONG else FuturesSide.SHORT,
            o.decimal("closedSize") ?: o.decimal("qty"),
            o.decimal("avgEntryPrice"),
            o.decimal("avgExitPrice"),
            o.decimal("closedPnl"),
            fees.takeIf { it.isNotEmpty() }?.reduce { a, b -> a + b },
            BybitFuturesRows.settlement(symbol),
            "",
            o.toString(),
        )
    }

    /**
     * The futures records of saved transaction log rows: entries of linear and inverse contracts. Their keys match the
     * file export's, with entries that agree in every keyed field numbered in turn as the file numbers them, so an
     * imported log and the API's add each change once.
     */
    fun logRecords(rows: List<ExchangeRow>): List<FuturesRecord> {
        val seen = mutableMapOf<String, Int>()
        return rows
            .filter { it.stream == BybitDecoder.LOG }
            .mapNotNull { row ->
                val o = Bybit.row(row.payload)
                val category = o.text("category")
                if (category !in CATEGORIES) return@mapNotNull null
                BybitLogLine(
                    o.text("type").uppercase(),
                    product(category),
                    o.text("symbol"),
                    o.text("currency"),
                    o.millis("transactionTime") ?: return@mapNotNull null,
                    o.decimal("qty"),
                    o.decimal("change"),
                    o.decimal("cashFlow") ?: ZERO,
                    o.decimal("fee") ?: ZERO,
                    o.decimal("funding") ?: ZERO,
                    o.text("tradeId"),
                    o.text("orderId"),
                    o.text("side"),
                    null,
                    o.decimal("tradePrice"),
                    0,
                    row.payload,
                    "bybit.api.log",
                ) to row.key
            }.sortedWith(compareBy({ it.first.atMillis }, { it.second }))
            .flatMap { (line, _) ->
                val identity = BybitFuturesRows.logIdentity(line)
                val occurrence = (seen[identity] ?: 0).also { seen[identity] = it + 1 }
                BybitFuturesRows.logRecords(line.copy(occurrence = occurrence))
            }
    }

    /** When the saved log shows trades of [category], so history windows without any are not requested. */
    fun tradeTimes(
        rows: List<ExchangeRow>,
        category: String,
    ): List<Long> =
        rows
            .filter { it.stream == BybitDecoder.LOG }
            .map { Bybit.row(it.payload) }
            .filter { it.text("category") == category && it.text("type").equals("TRADE", ignoreCase = true) }
            .mapNotNull { it.millis("transactionTime") }
            .sorted()

    private val ZERO = FuturesImports.ZERO

    private fun JsonObject.text(name: String): String = (this[name] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.content.orEmpty()

    private fun JsonObject.decimal(name: String): ExactDecimal? =
        text(name).takeIf { it.isNotBlank() }?.let { runCatching { ExactDecimal.parse(it) }.getOrNull() }

    private fun JsonObject.millis(name: String): Long? = text(name).toLongOrNull()
}
